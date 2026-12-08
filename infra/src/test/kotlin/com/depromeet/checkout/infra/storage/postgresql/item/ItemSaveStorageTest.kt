package com.depromeet.checkout.infra.storage.postgresql.item

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.item.CollectLevel
import com.depromeet.checkout.core.item.ItemError
import com.depromeet.checkout.core.item.ItemFailReason
import com.depromeet.checkout.core.item.ItemLimitSettings
import com.depromeet.checkout.core.item.ItemReclassifyOutcome
import com.depromeet.checkout.core.item.ItemRetryOutcome
import com.depromeet.checkout.core.item.ItemSaveOutcome
import com.depromeet.checkout.core.item.ItemWriteService
import com.depromeet.checkout.core.item.Platform
import com.depromeet.checkout.core.item.ProcessStatus
import com.depromeet.checkout.core.item.SavedItem
import com.depromeet.checkout.core.item.SavedItemInsertResult
import com.depromeet.checkout.core.item.SavedItemRepository
import com.depromeet.checkout.core.job.ProcessingJobRepository
import com.depromeet.checkout.core.member.Member
import com.depromeet.checkout.core.member.MemberRepository
import com.depromeet.checkout.core.member.TermsType
import com.depromeet.checkout.infra.storage.postgresql.StorageTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.support.TransactionTemplate
import java.util.Optional
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals

/**
 * 링크 저장(I-1) · 메모(S-6) · 재분류(S-9) · 다시 정리(I-3)가 실제 DB 에서 동시 요청을 막는지. 저장소 테스트에는 core 서비스가 올라오지 않아
 * [ItemWriteService] 를 직접 만들고, 서비스의 `@Transactional` 대신 [TransactionTemplate] 으로 트랜잭션을 연다.
 */
class ItemSaveStorageTest : StorageTest() {
    @Autowired
    private lateinit var memberRepository: MemberRepository

    @Autowired
    private lateinit var savedItemRepository: SavedItemRepository

    @Autowired
    private lateinit var jobRepository: ProcessingJobRepository

    @Autowired
    private lateinit var transactionTemplate: TransactionTemplate

    private val writeService by lazy {
        ItemWriteService(
            memberRepository,
            savedItemRepository,
            jobRepository,
            ItemLimitSettings(saveDaily = LIMIT, retryDaily = LIMIT, reclassifyDaily = LIMIT),
        )
    }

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
    fun `같은 메모를 동시에 보내도 version 은 한 번만 오르고 임베딩 작업은 하나다`() {
        val memberId = agreedMember()
        val itemId = (savedItemRepository.insert(newItem(memberId)) as SavedItemInsertResult.Inserted).id
        savedItemRepository.updateProcessStatus(itemId, ProcessStatus.DONE, null, NOW)

        val jobIds = concurrently(4) { Optional.ofNullable(changeMemo(itemId, "새 메모")) }

        assertEquals(1, jobIds.count { (it as Optional<*>).isPresent })
        val item = savedItemRepository.findById(itemId)!!
        assertEquals("새 메모", item.memo)
        assertEquals(1, item.version)
        assertEquals(1, countJobs(memberId))
    }

    @Test
    fun `저장물을 잠그고 읽은 트랜잭션이 끝날 때까지 메모 지우기는 기다린다`() {
        val memberId = agreedMember()
        val itemId = (savedItemRepository.insert(newItem(memberId)) as SavedItemInsertResult.Inserted).id
        savedItemRepository.updateProcessStatus(itemId, ProcessStatus.DONE, null, NOW)
        changeMemo(itemId, "메모")
        val locked = CountDownLatch(1)
        val memoCleared = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor()

        try {
            val clearing = executor.submit {
                locked.await()
                changeMemo(itemId, null)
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
    fun `같은 회원이 동시에 한도보다 많이 재분류를 요청해도 한도만큼만 받아들인다`() {
        val memberId = agreedMember()
        val itemIds = (1..LIMIT + 2).map { unclassifiedItem(memberId, it) }

        val results = concurrently(itemIds.size) { i -> reclassify(memberId, itemIds[i - 1]) }

        assertEquals(LIMIT, results.count { it is ItemReclassifyOutcome })
        assertEquals(2, results.count { it == ItemError.ITEM_RECLASSIFY_LIMIT_EXCEEDED })
        assertEquals(LIMIT.toLong(), countJobs(memberId))
    }

    @Test
    fun `같은 저장물에 동시에 재분류를 요청해도 하나만 받아들이고 나머지는 재분류 중이라 409 다`() {
        val memberId = agreedMember()
        val itemId = unclassifiedItem(memberId, 1)

        val results = concurrently(4) { reclassify(memberId, itemId) }

        assertEquals(1, results.count { it is ItemReclassifyOutcome })
        assertEquals(3, results.count { it == ItemError.ITEM_RECLASSIFY_NOT_ALLOWED })
        assertEquals(1, countJobs(memberId))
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
        transactionTemplate.execute { writeService.retry(memberId, itemId, NOW) }!!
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

    /** 재분류 결과나 에러 코드. */
    private fun reclassify(memberId: Long, itemId: Long): Any = try {
        transactionTemplate.execute { writeService.reclassify(memberId, itemId, NOW) }!!
    } catch (e: AppException) {
        e.errorCode
    }

    /** 정리가 끝난 미분류 저장물. */
    private fun unclassifiedItem(memberId: Long, number: Int): Long {
        val id = savedItemRepository.insert(
            SavedItem.create(
                memberId = memberId,
                originalUrl = "https://example.com/reclassify/$number",
                normalizedUrl = "https://example.com/reclassify/$number",
                normalizedUrlHash = number.toString(16).padStart(64, 'c'),
                platform = Platform.OTHER,
                collectLevel = CollectLevel.LINK_MEMO,
                memo = null,
                now = NOW,
            ),
        ).id
        savedItemRepository.updateProcessStatus(id, ProcessStatus.DONE, null, NOW)
        return id
    }

    private fun changeMemo(itemId: Long, memo: String?): Long? =
        transactionTemplate.execute { writeService.changeMemo(itemId, memo, NOW) }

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
        transactionTemplate.execute { writeService.save(memberId, url, null, NOW) }!!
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

    private fun agreedMember(): Long {
        val member = memberRepository.save(Member.create("회원", null, NOW))
        val required = TermsType.entries.filter { it.required }.toSet()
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
