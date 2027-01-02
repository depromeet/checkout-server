package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.job.FakeJobQueue
import com.depromeet.checkout.core.job.FakeProcessingJobRepository
import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobStatus
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.job.ProcessingJobRepository
import com.depromeet.checkout.core.llm.LlmError
import com.depromeet.checkout.core.member.AuthError
import com.depromeet.checkout.core.member.FakeMemberRepository
import com.depromeet.checkout.core.member.agreedMember
import com.depromeet.checkout.core.member.aiTransferWithdrawnMember
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** 모두 다시 정리(S-14, spec `be/api-collection.md` 7절). */
class ItemRetryAllTest {
    private val clock = FixedClock(NOW)
    private val items = FakeSavedItemRepository()
    private val members = FakeMemberRepository()
    private val jobs = FakeProcessingJobRepository { items.findById(it)?.memberId }
    private val queue = FakeJobQueue()
    private val service = itemService(items, members, jobs, queue, clock = clock)
    private val memberId = members.save(agreedMember()).id!!

    @Test
    fun `정리하지 못한 것을 50개씩 묶어 다시 정리하고 몇 개든 한 번으로 센다`() {
        val ids = List(60) { failed() }

        val result = service.retryAll(memberId)

        assertEquals(60, result.acceptedCount)
        assertEquals(1, result.retryLimit.used)
        assertEquals(1, service.limits(memberId).retry.used)
        val created = jobs.all()
        assertTrue(
            created.all {
                it.reason == JobReason.RETRY &&
                    it.jobType == JobType.ANALYZE &&
                    it.status == JobStatus.PENDING
            },
        )
        assertEquals(listOf(50, 10), created.groupBy { it.groupId!! }.values.map { it.size })
        assertEquals(ids.reversed(), created.map { it.savedItemId })
        assertTrue(queue.published.isEmpty())
        val cards = service.cardStatus(memberId, ids.take(50)).items
        assertTrue(cards.all { it.retrying && it.processStatus == ProcessStatus.FAILED })
    }

    @Test
    fun `메모가 있는 것과 오늘 하루 한도로 실패한 것과 다른 회원의 것은 넣지 않는다`() {
        val target = failed()
        val failedBefore = failed(reason = ItemFailReason.DAILY_LIMIT).also {
            limitFailure(it, NOW.minus(Duration.ofDays(1)))
        }
        failed(memo = "메모")
        failed(reason = ItemFailReason.DAILY_LIMIT).also { limitFailure(it, NOW) }
        failed(owner = members.save(agreedMember()).id!!)
        val before = jobs.all().size

        val result = service.retryAll(memberId)

        assertEquals(2, result.acceptedCount)
        assertEquals(setOf(target, failedBefore), jobs.all().drop(before).map { it.savedItemId }.toSet())
    }

    @Test
    fun `두 번 눌러도 이미 다시 정리하는 중인 것은 넣지 않고 횟수도 세지 않는다`() {
        failed()
        service.retryAll(memberId)

        val again = service.retryAll(memberId)

        assertEquals(0, again.acceptedCount)
        assertEquals(1, again.retryLimit.used)
        val another = failed()
        assertEquals(1, service.retryAll(memberId).acceptedCount)
        assertEquals(another, jobs.all().last().savedItemId)
    }

    @Test
    fun `오늘 다섯 번을 다 썼으면 거절하고 다시 정리할 것이 없으면 거절하지 않는다`() {
        repeat(5) {
            clock.advance(Duration.ofSeconds(1))
            service.retry(memberId, failed())
        }
        assertEquals(0, service.retryAll(memberId).acceptedCount)
        failed()

        val error = assertFailsWith<AppException> { service.retryAll(memberId) }

        assertEquals(ItemError.ITEM_RETRY_LIMIT_EXCEEDED, error.errorCode)
    }

    @Test
    fun `하나씩 다시 정리한 것과 모두 다시 정리한 것을 합쳐 센다`() {
        service.retry(memberId, failed())
        clock.advance(Duration.ofSeconds(1))
        repeat(3) { failed() }
        service.retryAll(memberId)
        clock.advance(Duration.ofSeconds(1))
        repeat(2) { failed() }

        assertEquals(3, service.retryAll(memberId).retryLimit.used)
    }

    @Test
    fun `동의를 철회했으면 거절한다`() {
        val withdrawn = members.save(aiTransferWithdrawnMember()).id!!

        val error = assertFailsWith<AppException> { service.retryAll(withdrawn) }

        assertEquals(AuthError.AUTH_TERMS_AGREEMENT_REQUIRED, error.errorCode)
    }

    @Test
    fun `요청을 처리하는 사이 정리가 끝난 것은 다시 정리하지 않고 횟수도 세지 않는다`() {
        val itemId = failed()
        service.retryAll(memberId)
        clock.advance(Duration.ofMinutes(1))
        // 목록과 작업 중 먼저 읽은 쪽 바로 뒤에 정리가 끝난 것으로 한다. 어느 쪽을 먼저 읽든 같아야 한다.
        val finishOnce = {
            jobs.all().filter { it.status.isActive }.forEach { job ->
                jobs.complete(job.id!!, jobs.start(job.id, clock.instant(), clock.instant())!!, clock.instant())
                items.updateProcessStatus(itemId, ProcessStatus.DONE, null, clock.instant())
            }
        }
        val racingItems = object : SavedItemRepository by items {
            override fun findAttentionItems(
                memberId: Long,
                group: AttentionGroup,
                after: ItemCursor?,
                limit: Int,
                batchId: Long?,
            ) = items.findAttentionItems(memberId, group, after, limit, batchId).also { finishOnce() }
        }
        val racingJobs = object : ProcessingJobRepository by jobs {
            override fun findUnsettledByMember(memberId: Long) =
                jobs.findUnsettledByMember(memberId).also { finishOnce() }
        }

        val result = itemService(racingItems, members, racingJobs, queue, clock = clock).retryAll(memberId)

        assertEquals(0, result.acceptedCount)
        assertEquals(1, result.retryLimit.used)
        assertEquals(ProcessStatus.DONE, items.findById(itemId)!!.processStatus)
        assertTrue(jobs.all().none { it.status.isActive })
    }

    @Test
    fun `시작하지 못한 채 마감이 지난 다시 정리는 끝내고 새로 다시 정리한다`() {
        repeat(3) { failed() }
        service.retryAll(memberId)
        val before = jobs.all().map { it.id!! }
        clock.advance(Duration.ofHours(1))

        val result = service.retryAll(memberId)

        assertEquals(3, result.acceptedCount)
        assertEquals(2, result.retryLimit.used)
        before.map { jobs.findById(it)!! }.forEach {
            assertEquals(JobStatus.FAILED, it.status)
            assertEquals(ItemJobError.PROCESSING_TIME_LIMIT.name, it.lastErrorCode)
        }
        assertEquals(3, jobs.all().count { it.status.isActive })
    }

    @Test
    fun `카테고리가 없는 정리 실패는 정리 전으로 되돌리고 있는 것은 정리 실패 그대로 둔다`() {
        val withoutCategory = failed(category = null)
        val withCategory = failed()

        assertEquals(2, service.retryAll(memberId).acceptedCount)

        assertEquals(ProcessStatus.PENDING, items.findById(withoutCategory)!!.processStatus)
        assertEquals(ProcessStatus.FAILED, items.findById(withCategory)!!.processStatus)
    }

    @Test
    fun `앞선 요청을 기다리다 날이 바뀌면 바뀐 날의 횟수로 센다`() {
        val midnight = Instant.parse("2027-01-01T15:00:00Z")
        clock.advance(Duration.between(NOW, midnight.minusSeconds(1)))
        repeat(5) { service.retry(memberId, failed()) }
        failed()
        members.beforeLock = { clock.advance(Duration.ofSeconds(1)) }

        val result = service.retryAll(memberId)

        assertEquals(1, result.acceptedCount)
        assertEquals(ItemDailyLimit(1, 5, midnight.plus(Duration.ofDays(1))), result.retryLimit)
    }

    private fun failed(
        reason: ItemFailReason = ItemFailReason.TEMPORARY,
        memo: String? = null,
        owner: Long = memberId,
        category: Category? = Category.ETC,
    ): Long = items.put(
        savedItem(
            memberId = owner,
            memo = memo,
            processStatus = ProcessStatus.FAILED,
            failCode = reason,
            category = category,
        ),
    ).id!!

    private fun limitFailure(itemId: Long, at: Instant) {
        val job = jobs.create(ProcessingJob.create(itemId, JobType.ANALYZE, JobReason.INITIAL, at))!!
        jobs.start(job.id!!, at, at)
        jobs.fail(job.id!!, 1, LlmError.LLM_LIMIT_EXCEEDED.name, null, at)
    }

    companion object {
        private val NOW = Instant.parse("2027-01-01T03:00:00Z")
    }
}
