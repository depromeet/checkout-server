package com.depromeet.checkout.infra.storage.postgresql.item

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.item.Category
import com.depromeet.checkout.core.item.ImportBatchRepository
import com.depromeet.checkout.core.item.ItemError
import com.depromeet.checkout.core.item.ItemFailReason
import com.depromeet.checkout.core.item.ItemJobError
import com.depromeet.checkout.core.item.ItemLimitSettings
import com.depromeet.checkout.core.item.ItemMemoOutcome
import com.depromeet.checkout.core.item.ItemRetryOutcome
import com.depromeet.checkout.core.item.ItemSaveOutcome
import com.depromeet.checkout.core.item.ItemWriteService
import com.depromeet.checkout.core.item.MemoClassification
import com.depromeet.checkout.core.item.ProcessStatus
import com.depromeet.checkout.core.item.ProcessingDeadline
import com.depromeet.checkout.core.item.SavedItem
import com.depromeet.checkout.core.item.SavedItemInsertResult
import com.depromeet.checkout.core.item.SavedItemRepository
import com.depromeet.checkout.core.job.JobCompletionService
import com.depromeet.checkout.core.job.JobFailure
import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobResult
import com.depromeet.checkout.core.job.JobStatus
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.job.ProcessingJobRepository
import com.depromeet.checkout.core.link.CollectLevel
import com.depromeet.checkout.core.link.Platform
import com.depromeet.checkout.core.member.Member
import com.depromeet.checkout.core.member.MemberAccountService
import com.depromeet.checkout.core.member.MemberConsentService
import com.depromeet.checkout.core.member.MemberRepository
import com.depromeet.checkout.core.member.TermsType
import com.depromeet.checkout.infra.storage.postgresql.StorageTest
import com.depromeet.checkout.infra.storage.postgresql.transactionalProxy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.config.AutowireCapableBeanFactory
import org.springframework.transaction.support.TransactionTemplate
import java.time.Duration
import java.time.Instant
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 링크 저장(I-1) · 메모(S-6) · 재분류(S-9) · 다시 정리(I-3)가 실제 DB 에서 동시 요청을 막는지. 저장소 테스트에는 core 서비스가 올라오지 않아
 * [ItemWriteService] 를 직접 만들고, Spring 이 입힌 `@Transactional` 프록시([transactionalProxy])로 부른다.
 */
class ItemSaveStorageTest : StorageTest() {
    @Autowired
    private lateinit var memberRepository: MemberRepository

    @Autowired
    private lateinit var savedItemRepository: SavedItemRepository

    @Autowired
    private lateinit var batchRepository: ImportBatchRepository

    @Autowired
    private lateinit var jobRepository: ProcessingJobRepository

    @Autowired
    private lateinit var transactionTemplate: TransactionTemplate

    @Autowired
    private lateinit var beanFactory: AutowireCapableBeanFactory

    private val writeService by lazy { writeService(jobRepository) }

    private fun writeService(jobs: ProcessingJobRepository): ItemWriteService = beanFactory.transactionalProxy(
        ItemWriteService(
            memberRepository,
            MemberConsentService(memberRepository),
            savedItemRepository,
            batchRepository,
            jobs,
            ItemLimitSettings(
                LIMIT,
                retryDaily = LIMIT,
                reclassifyDaily = LIMIT,
                imageWeekly = LIMIT,
                imageBatch = 20,
            ),
            ProcessingDeadline(Duration.ofMinutes(5), Duration.ofHours(1)),
            MemberAccountService(memberRepository),
            FixedClock(NOW),
        ),
    )

    @Test
    fun `같은 회원이 동시에 한도보다 많이 보내도 한도만큼만 저장한다`() {
        val memberId = agreedMember()

        val results = concurrently(LIMIT + 3) { i -> save(memberId, "https://example.com/$i") }

        assertEquals(LIMIT, results.count { it is ItemSaveOutcome.Saved })
        assertEquals(3, results.count { it is ItemError })
        assertEquals(LIMIT.toLong(), countItems(memberId))
    }

    @Test
    fun `같은 링크를 동시에 보내도 저장물은 하나만 생기고 나머지는 이미 저장한 링크다`() {
        val memberId = agreedMember()

        val results = concurrently(4) { save(memberId, "https://example.com/a") }

        assertEquals(1, results.count { it is ItemSaveOutcome.Saved })
        assertEquals(3, results.count { it is ItemSaveOutcome.AlreadySaved })
        assertEquals(1, countItems(memberId))
        assertEquals(1, countJobs(memberId))
    }

    @Test
    fun `정리 실패 저장물에 다른 메모를 동시에 보내도 진행 중인 메모 자동 분류 작업은 하나다`() {
        val memberId = agreedMember()
        val itemId = (savedItemRepository.insert(newItem(memberId)) as SavedItemInsertResult.Inserted).id
        savedItemRepository.updateProcessStatus(itemId, ProcessStatus.FAILED, ItemFailReason.ACCESS_DENIED, NOW)

        concurrently(4) { i -> changeMemo(memberId, itemId, "메모 $i") }

        val active = jdbcTemplate.queryForObject(
            "select count(*) from processing_job where saved_item_id = ? and job_type = 'ANALYZE' " +
                "and reason = 'MEMO_WRITTEN' and status in ('PENDING', 'QUEUED', 'RUNNING')",
            Long::class.java,
            itemId,
        )
        assertEquals(1, active)
    }

    @Test
    fun `메모 자동 분류 작업을 끝내는 워커와 메모 수정이 겹쳐도 교착되지 않는다`() {
        val memberId = agreedMember()
        val itemId = (savedItemRepository.insert(newItem(memberId)) as SavedItemInsertResult.Inserted).id
        savedItemRepository.updateProcessStatus(itemId, ProcessStatus.FAILED, ItemFailReason.ACCESS_DENIED, NOW)
        changeMemo(memberId, itemId, "처음 메모")
        val classifyJobId = jobRepository.findLatestAnalyze(itemId)!!.id!!
        val workerLocked = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)

        try {
            // 워커의 완료 트랜잭션: 작업 행을 먼저 바꾸고(JobCompletionService) 저장물 행을 바꾼다(결과 저장).
            val worker = executor.submit {
                transactionTemplate.executeWithoutResult {
                    jdbcTemplate.update("update processing_job set status = 'DONE' where id = ?", classifyJobId)
                    workerLocked.countDown()
                    awaitLockWait()
                    jdbcTemplate.update("update saved_item set version = version + 1 where id = ?", itemId)
                }
            }
            workerLocked.await(5, TimeUnit.SECONDS)
            val memo = executor.submit(Callable { changeMemo(memberId, itemId, "고친 메모") })

            worker.get(10, TimeUnit.SECONDS)
            memo.get(10, TimeUnit.SECONDS)

            assertEquals("고친 메모", savedItemRepository.findById(itemId)!!.memo)
            // 워커가 먼저 결과를 냈으므로 저장물마다 한 번을 이미 썼다. 메모만 바꾸고 새로 분류하지 않는다.
            assertEquals(classifyJobId, jobRepository.findLatestAnalyze(itemId)!!.id)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `같은 메모를 동시에 보내도 version 은 한 번만 오르고 임베딩 · 분류 작업은 하나씩이다`() {
        val memberId = agreedMember()
        val itemId = (savedItemRepository.insert(newItem(memberId)) as SavedItemInsertResult.Inserted).id
        savedItemRepository.updateProcessStatus(itemId, ProcessStatus.DONE, null, NOW)

        val outcomes = concurrently(4) { changeMemo(memberId, itemId, "새 메모") }

        assertEquals(1, outcomes.count { (it as ItemMemoOutcome).jobIds.isNotEmpty() })
        val item = savedItemRepository.findById(itemId)!!
        assertEquals("새 메모", item.memo)
        assertEquals(1, item.version)
        assertEquals(
            listOf(JobReason.MEMO_CHANGED, JobReason.MEMO_WRITTEN),
            jobRepository.findActive(itemId).map {
                it.reason
            }.sorted(),
        )
    }

    @Test
    fun `저장물을 잠그고 읽은 트랜잭션이 끝날 때까지 메모 지우기는 기다린다`() {
        val memberId = agreedMember()
        val itemId = (savedItemRepository.insert(newItem(memberId)) as SavedItemInsertResult.Inserted).id
        savedItemRepository.updateProcessStatus(itemId, ProcessStatus.DONE, null, NOW)
        changeMemo(memberId, itemId, "메모")
        val locked = CountDownLatch(1)
        val memoCleared = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor()

        try {
            val clearing = executor.submit {
                locked.await()
                changeMemo(memberId, itemId, null)
                memoCleared.countDown()
            }
            val clearedWhileLocked = transactionTemplate.execute {
                savedItemRepository.findByIdLocked(itemId)
                locked.countDown()
                memoCleared.await(500, TimeUnit.MILLISECONDS)
            }
            clearing.get(10, TimeUnit.SECONDS)

            assertEquals(false, clearedWhileLocked)
            assertEquals(null, savedItemRepository.findById(itemId)!!.memo)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `같은 회원이 여러 저장물에 동시에 메모를 써도 하루 한도만큼만 분류를 시작한다`() {
        val memberId = agreedMember()
        val itemIds = (1..LIMIT + 2).map { linkOnlyItem(memberId, it) }

        val results = concurrently(itemIds.size) { i -> changeMemo(memberId, itemIds[i - 1], "고친 메모").classification }

        assertEquals(LIMIT, results.count { it == MemoClassification.STARTED })
        assertEquals(2, results.count { it == MemoClassification.LIMIT_REACHED })
        assertEquals(LIMIT, itemIds.count { jobRepository.findLatestAnalyze(it) != null })
        assertTrue(itemIds.all { savedItemRepository.findById(it)!!.memo == "고친 메모" })
    }

    @Test
    fun `분류하지 못한 메모를 그대로 다시 저장하는 사이 카테고리를 직접 고르거나 지우면 분류를 시작하지 않는다`() {
        val memberId = agreedMember()
        val changes = listOf<(Long) -> Unit>(
            { savedItemRepository.changeCategory(it, Category.SHOPPING, NOW) },
            { savedItemRepository.delete(it, NOW) },
        )

        changes.forEachIndexed { i, change ->
            val itemId = linkOnlyItem(memberId, i + 1)
            // 분류하기로 정하면서 저장물을 읽은 뒤, 작업을 만들기 전에 다른 요청이 먼저 끝난다.
            val jobs = object : ProcessingJobRepository by jobRepository {
                override fun findMemoWrittenSince(memberIds: Collection<Long>, since: Instant): List<ProcessingJob> {
                    CompletableFuture.runAsync { change(itemId) }.get(5, TimeUnit.SECONDS)
                    return jobRepository.findMemoWrittenSince(memberIds, since)
                }
            }

            val outcome = writeService(jobs).changeMemo(memberId, itemId, "메모")

            assertEquals(MemoClassification.NONE, outcome.classification, "$i")
            assertEquals(null, jobRepository.findLatestAnalyze(itemId), "$i")
        }
    }

    @Test
    fun `메모를 써서 시작한 분류의 결과를 저장하지 못하면 완료도 되돌려 한 번 쓴 것으로 남지 않는다`() {
        val memberId = agreedMember()
        val itemId = linkOnlyItem(memberId, 1)
        changeMemo(memberId, itemId, "고친 메모")
        val jobId = jobRepository.findLatestAnalyze(itemId)!!.id!!
        val attempt = jobRepository.start(jobId, NOW, NOW)!!
        val completion = beanFactory.transactionalProxy(JobCompletionService(jobRepository, FixedClock(NOW)))

        assertThrows<JobFailure> {
            completion.complete(jobId, attempt, JobResult { throw JobFailure(ItemJobError.ITEM_VERSION_CONFLICT) })
        }

        assertEquals(JobStatus.RUNNING, jobRepository.findById(jobId)!!.status)
        assertFalse(jobRepository.existsMemoWrittenResult(itemId))
    }

    @Test
    fun `링크만 저장된 자료의 분류가 오류로 끝나면 AI 가 고른 카테고리를 기타로 두고 직접 고른 것은 그대로 둔다`() {
        val memberId = agreedMember()
        val (byAi, byUser) = listOf(1, 2).map { linkOnlyItem(memberId, it) }
        jdbcTemplate.update("update saved_item set category = 'PLACE', category_source = 'AI' where id = ?", byAi)
        jdbcTemplate.update("update saved_item set category = 'PLACE', category_source = 'USER' where id = ?", byUser)

        listOf(byAi, byUser).forEach { savedItemRepository.fallBackToEtc(it, NOW) }

        assertEquals(Category.ETC, savedItemRepository.findById(byAi)!!.category)
        assertEquals(Category.PLACE, savedItemRepository.findById(byUser)!!.category)
    }

    @Test
    fun `같은 회원이 동시에 한도보다 많이 다시 정리를 요청해도 한도만큼만 받아들인다`() {
        val memberId = agreedMember()
        val itemIds = (1..LIMIT + 2).map { failedItem(memberId, it) }

        val results = concurrently(itemIds.size) { i -> retry(memberId, itemIds[i - 1]) }

        assertEquals(LIMIT, results.count { it is ItemRetryOutcome })
        assertEquals(2, results.count { it == ItemError.ITEM_RETRY_LIMIT_EXCEEDED })
        assertEquals(LIMIT.toLong(), countJobs(memberId))
        assertEquals(2, itemIds.count { savedItemRepository.findById(it)!!.processStatus == ProcessStatus.FAILED })
    }

    @Test
    fun `같은 저장물에 동시에 다시 정리를 요청해도 하나만 받아들이고 나머지는 409 다`() {
        val memberId = agreedMember()
        val itemId = failedItem(memberId, 1)

        val results = concurrently(4) { retry(memberId, itemId) }

        assertEquals(1, results.count { it is ItemRetryOutcome })
        assertEquals(3, results.count { it == ItemError.ITEM_RETRY_NOT_ALLOWED })
        assertEquals(1, countJobs(memberId))
        assertEquals(ProcessStatus.PENDING, savedItemRepository.findById(itemId)!!.processStatus)
    }

    /** 다시 정리 결과나 에러 코드. */
    private fun retry(memberId: Long, itemId: Long): Any = try {
        writeService.retry(memberId, itemId, NOW)
    } catch (e: AppException) {
        e.errorCode
    }

    /** 일시적 오류로 정리 실패한 저장물. */
    private fun failedItem(memberId: Long, number: Int): Long {
        val id = savedItemRepository.insert(
            SavedItem.create(
                memberId = memberId,
                originalUrl = "https://example.com/retry/$number",
                normalizedUrl = "https://example.com/retry/$number",
                normalizedUrlHash = number.toString(16).padStart(64, 'd'),
                platform = Platform.OTHER,
                collectLevel = CollectLevel.AUTO,
                memo = null,
                now = NOW,
            ),
        ).id
        savedItemRepository.updateProcessStatus(id, ProcessStatus.FAILED, ItemFailReason.TEMPORARY, NOW)
        return id
    }

    /** 정리가 끝난 링크만 저장된 자료. 저장할 때 쓴 메모가 있고 메모를 고쳐 분류한 적은 없다. */
    private fun linkOnlyItem(memberId: Long, number: Int): Long {
        val id = savedItemRepository.insert(
            SavedItem.create(
                memberId = memberId,
                originalUrl = "https://example.com/link-only/$number",
                normalizedUrl = "https://example.com/link-only/$number",
                normalizedUrlHash = number.toString(16).padStart(64, 'c'),
                platform = Platform.OTHER,
                collectLevel = CollectLevel.LINK_MEMO,
                memo = "메모",
                now = NOW,
            ),
        ).id
        savedItemRepository.updateProcessStatus(id, ProcessStatus.DONE, null, NOW)
        return id
    }

    private fun changeMemo(memberId: Long, itemId: Long, memo: String?): ItemMemoOutcome =
        writeService.changeMemo(memberId, itemId, memo)

    private fun newItem(memberId: Long) = SavedItem.create(
        memberId = memberId,
        originalUrl = "https://example.com/memo",
        normalizedUrl = "https://example.com/memo",
        normalizedUrlHash = "b".repeat(64),
        platform = Platform.OTHER,
        collectLevel = CollectLevel.AUTO,
        memo = null,
        now = NOW,
    )

    /** 저장 결과나 에러 코드. */
    private fun save(memberId: Long, url: String): Any = try {
        writeService.save(memberId, url, null, NOW)
    } catch (e: AppException) {
        e.errorCode
    }

    private fun concurrently(count: Int, task: (Int) -> Any): List<Any> {
        val ready = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(count)
        return try {
            val futures = (1..count).map { i ->
                executor.submit(
                    Callable {
                        ready.await()
                        task(i)
                    },
                )
            }
            ready.countDown()
            futures.map {
                try {
                    it.get(20, TimeUnit.SECONDS)
                } catch (e: ExecutionException) {
                    throw e.cause!!
                }
            }
        } finally {
            executor.shutdownNow()
        }
    }

    /** 다른 트랜잭션이 잠금을 기다릴 때까지 기다린다. 5초가 지나면 그대로 간다. */
    private fun awaitLockWait() {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < until) {
            val waiting = jdbcTemplate.queryForObject(
                "select count(*) from pg_stat_activity where wait_event_type = 'Lock' and datname = current_database()",
                Long::class.java,
            )!!
            if (waiting > 0) return
            Thread.sleep(20)
        }
    }

    private fun agreedMember(): Long {
        val member = memberRepository.save(Member.create("회원", null, NOW))
        val required = TermsType.entries.filter { it.required }.associateWith { it.currentVersion }
        memberRepository.appendTermsAgreements(member.id!!, member.newTermsAgreements(required, NOW), NOW)
        return member.id!!
    }

    private fun countItems(memberId: Long): Long =
        jdbcTemplate.queryForObject("select count(*) from saved_item where member_id = ?", Long::class.java, memberId)!!

    private fun countJobs(memberId: Long): Long = jdbcTemplate.queryForObject(
        "select count(*) from processing_job j join saved_item s on s.id = j.saved_item_id where s.member_id = ?",
        Long::class.java,
        memberId,
    )!!

    companion object {
        private const val LIMIT = 3
    }
}
