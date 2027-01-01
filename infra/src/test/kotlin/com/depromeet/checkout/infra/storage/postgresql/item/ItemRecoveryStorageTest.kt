package com.depromeet.checkout.infra.storage.postgresql.item

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.item.ImportBatchRepository
import com.depromeet.checkout.core.item.ItemLimitSettings
import com.depromeet.checkout.core.item.ItemWriteService
import com.depromeet.checkout.core.item.ProcessStatus
import com.depromeet.checkout.core.item.ProcessingDeadline
import com.depromeet.checkout.core.item.SavedItem
import com.depromeet.checkout.core.item.SavedItemEmbedding
import com.depromeet.checkout.core.item.SavedItemInsertResult
import com.depromeet.checkout.core.item.SavedItemRepository
import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobType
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
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.config.AutowireCapableBeanFactory
import java.time.Duration
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** 멈춘 저장물을 다시 챙기는 예약 작업의 후보 조회와, 예약 작업이 동시에 돌 때 작업이 하나만 생기는지. */
class ItemRecoveryStorageTest : StorageTest() {
    @Autowired
    private lateinit var memberRepository: MemberRepository

    @Autowired
    private lateinit var savedItemRepository: SavedItemRepository

    @Autowired
    private lateinit var batchRepository: ImportBatchRepository

    @Autowired
    private lateinit var jobRepository: ProcessingJobRepository

    @Autowired
    private lateinit var beanFactory: AutowireCapableBeanFactory

    private val clock = FixedClock(NOW)

    private val writeService by lazy {
        beanFactory.transactionalProxy(
            ItemWriteService(
                memberRepository,
                MemberConsentService(memberRepository),
                savedItemRepository,
                batchRepository,
                jobRepository,
                ItemLimitSettings(10, retryDaily = 10, reclassifyDaily = 10, imageWeekly = 10, imageBatch = 20),
                ProcessingDeadline(Duration.ofMinutes(5), Duration.ofHours(1)),
                MemberAccountService(memberRepository),
                clock,
            ),
        )
    }

    private var itemNumber = 0

    @Test
    fun `벡터 재생성 후보는 내용이 있는데 벡터가 없거나 벡터가 낡은 정리 완료 저장물이다`() {
        val withoutVector = item(ProcessStatus.DONE, memo = "카페")
        val stale = item(ProcessStatus.DONE, memo = "카페").also {
            embed(it, version = 0)
            jdbcTemplate.update("update saved_item set version = 1 where id = ?", it)
        }
        val withoutContent = item(ProcessStatus.DONE, memo = null).also {
            embed(it, version = 0)
            jdbcTemplate.update("update saved_item set version = 1 where id = ?", it)
        }
        item(ProcessStatus.DONE, memo = "카페").also { embed(it, version = 0) }
        item(ProcessStatus.DONE, memo = null)
        item(ProcessStatus.FAILED, memo = "카페")
        item(ProcessStatus.PENDING, memo = "카페")
        savedItemRepository.delete(item(ProcessStatus.DONE, memo = "카페"), NOW)

        assertEquals(
            listOf(withoutVector, stale, withoutContent),
            savedItemRepository.findIdsWithoutFreshEmbeddingAfter(0, 10),
        )
        assertEquals(listOf(withoutVector), savedItemRepository.findIdsWithoutFreshEmbeddingAfter(0, 1))
        assertEquals(
            listOf(stale, withoutContent),
            savedItemRepository.findIdsWithoutFreshEmbeddingAfter(withoutVector, 10),
        )
    }

    @Test
    fun `이어 갈 후보는 지우지 않은 정리 전 저장물이다`() {
        val first = item(ProcessStatus.PENDING)
        val second = item(ProcessStatus.PENDING)
        listOf(ProcessStatus.PROCESSING, ProcessStatus.DONE, ProcessStatus.FAILED).forEach { item(it) }
        savedItemRepository.delete(item(ProcessStatus.PENDING), NOW)

        assertEquals(listOf(first, second), savedItemRepository.findPendingIdsAfter(0, 10))
        assertEquals(listOf(second), savedItemRepository.findPendingIdsAfter(first, 10))
    }

    @Test
    fun `앞의 정리 작업은 처음 정리와 다시 정리만 찾는다`() {
        val itemId = item(ProcessStatus.FAILED)
        val initial = finished(itemId, JobType.ANALYZE, JobReason.INITIAL)
        finished(itemId, JobType.EMBED, JobReason.INITIAL)
        finished(itemId, JobType.ANALYZE, JobReason.MEMO_CLASSIFY)
        val retry = finished(itemId, JobType.ANALYZE, JobReason.RETRY)
        finished(item(ProcessStatus.FAILED), JobType.ANALYZE, JobReason.INITIAL)

        assertEquals(initial, jobRepository.findProcessingAnalyzeBefore(itemId, retry)?.id)
        assertNull(jobRepository.findProcessingAnalyzeBefore(itemId, initial))
    }

    @Test
    fun `벡터 작업을 나중에 만든 것부터 모두 준다`() {
        val itemId = item(ProcessStatus.DONE)
        val embeds = List(3) { finished(itemId, JobType.EMBED, JobReason.MEMO_CHANGED) }
        finished(itemId, JobType.ANALYZE, JobReason.CATEGORY_CHANGED)

        assertEquals(embeds.reversed(), jobRepository.findEmbeds(itemId).map { it.id })
    }

    @Test
    fun `메모를 바꾼 시각과 그때 만든 벡터 작업의 시각이 DB 에서도 같다`() {
        // 다시 만드는 횟수를 이 두 시각을 견줘 센다. DB 는 마이크로초까지만 담아 나노초가 있는 시각으로 본다.
        val itemId = item(ProcessStatus.DONE, memo = "카페")

        listOf(499L, 500L, 501L, 999L).forEachIndexed { i, nanos ->
            clock.advance(Duration.between(clock.instant(), NOW.plusSeconds(i + 1L).plusNanos(nanos)))
            writeService.changeMemo(memberId, itemId, "메모 $i".takeIf { i < 3 })
            val job = jobRepository.findEmbeds(itemId).first()

            assertEquals(savedItemRepository.findById(itemId)!!.updatedAt, job.createdAt)
            jdbcTemplate.update("update processing_job set status = 'DONE' where id = ?", job.id)
        }
    }

    @Test
    fun `벡터 재생성이 동시에 돌아도 벡터 작업은 하나만 생긴다`() {
        val itemId = item(ProcessStatus.DONE, memo = "카페")

        val created = concurrently { writeService.recreateEmbedding(itemId, NOW) }

        assertEquals(1, created.filterNotNull().size)
        assertEquals(1, countJobs(itemId))
    }

    @Test
    fun `정리 전 저장물 이어 가기가 동시에 돌아도 정리 작업은 하나만 생긴다`() {
        val itemId = item(ProcessStatus.PENDING)

        val created = concurrently { writeService.resumeStalled(itemId, NOW) }

        assertEquals(1, created.filterNotNull().size)
        assertEquals(1, countJobs(itemId))
    }

    private val memberId by lazy {
        val member = memberRepository.save(Member.create("회원", null, NOW))
        val required = TermsType.entries.filter { it.required }.associateWith { it.currentVersion }
        memberRepository.appendTermsAgreements(member.id!!, member.newTermsAgreements(required, NOW), NOW)
        member.id!!
    }

    private fun item(status: ProcessStatus, memo: String? = null): Long {
        val number = ++itemNumber
        val url = "https://example.com/recovery/$number"
        val id = savedItemRepository.insert(
            SavedItem.create(
                memberId = memberId,
                originalUrl = url,
                normalizedUrl = url,
                normalizedUrlHash = number.toString(16).padStart(64, 'e'),
                platform = Platform.OTHER,
                collectLevel = CollectLevel.LINK_MEMO,
                memo = memo,
                now = NOW,
            ),
        ).let { (it as SavedItemInsertResult.Inserted).id }
        jdbcTemplate.update("update saved_item set process_status = ? where id = ?", status.name, id)
        return id
    }

    private fun embed(itemId: Long, version: Long) {
        savedItemRepository.saveEmbedding(SavedItemEmbedding(itemId, memberId, floatArrayOf(1f), "model", version, NOW))
    }

    private fun finished(itemId: Long, type: JobType, reason: JobReason): Long {
        val id = jobRepository.create(ProcessingJob.create(itemId, type, reason, NOW))!!.id!!
        jdbcTemplate.update("update processing_job set status = 'DONE' where id = ?", id)
        return id
    }

    private fun countJobs(itemId: Long): Long = jdbcTemplate.queryForObject(
        "select count(*) from processing_job where saved_item_id = ?",
        Long::class.java,
        itemId,
    )!!

    private fun concurrently(task: () -> Long?): List<Long?> {
        val ready = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(4)
        return try {
            val futures = List(4) {
                executor.submit(
                    Callable {
                        ready.await()
                        task()
                    },
                )
            }
            ready.countDown()
            futures.map { it.get(30, TimeUnit.SECONDS) }
        } finally {
            executor.shutdownNow()
        }
    }
}
