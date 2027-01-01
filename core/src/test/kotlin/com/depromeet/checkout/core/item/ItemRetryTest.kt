package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.job.FakeJobQueue
import com.depromeet.checkout.core.job.FakeProcessingJobRepository
import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobStatus
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.llm.LlmError
import com.depromeet.checkout.core.member.AuthError
import com.depromeet.checkout.core.member.FakeMemberRepository
import com.depromeet.checkout.core.member.Member
import com.depromeet.checkout.core.member.agreedMember
import com.depromeet.checkout.core.member.aiTransferWithdrawnMember
import com.depromeet.checkout.core.member.signUpAgreed
import com.depromeet.checkout.core.member.withdrawAndSignUpAgain
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 다시 정리(I-3). 정리 실패 저장물을 정리 전으로 되돌리고 ANALYZE(`RETRY`) 작업으로 처음부터 다시 정리한다. */
class ItemRetryTest {
    private val clock = FixedClock(NOW)
    private val items = FakeSavedItemRepository()
    private val members = FakeMemberRepository()
    private val jobs = FakeProcessingJobRepository { items.findById(it)?.memberId }
    private val queue = FakeJobQueue()
    private val settings =
        ItemLimitSettings(linkWeekly = 20, retryDaily = 2, reclassifyDaily = 5, imageWeekly = 50, imageBatch = 20)
    private val service = itemService(items, members, jobs, queue, settings, clock = clock)
    private val memberId = members.save(agreedMember()).id!!

    @Test
    fun `정리 실패 저장물이면 정리 전으로 되돌리고 다시 정리 작업을 만들어 발행한다`() {
        val itemId = failed(ItemFailReason.TEMPORARY)

        val result = service.retry(memberId, itemId)

        val item = items.findById(itemId)!!
        assertEquals(ProcessStatus.PENDING, item.processStatus)
        assertNull(item.failCode)
        val job = jobs.all().last()
        assertEquals(
            Triple(itemId, JobType.ANALYZE, JobReason.RETRY),
            Triple(job.savedItemId, job.jobType, job.reason),
        )
        assertEquals(JobStatus.QUEUED, job.status)
        assertEquals(listOf(job.id), queue.published)
        assertEquals(ItemDailyLimit(1, 2, RESET_AT), result.retryLimit)
    }

    @Test
    fun `받아들이면 정리 전 카드를 준다`() {
        val itemId = failed(ItemFailReason.TEMPORARY)

        val card = service.retry(memberId, itemId).card

        assertEquals(itemId, card.itemId)
        assertEquals(ImportChip.PENDING, card.chip)
        assertNull(card.failReason)
        assertFalse(card.retryable)
        assertEquals(NOW, card.requestedAt)
    }

    @Test
    fun `다시 정리해도 version 과 직접 고른 카테고리와 메모는 그대로다`() {
        val itemId = items.put(
            savedItem(
                memberId = memberId,
                processStatus = ProcessStatus.FAILED,
                failCode = ItemFailReason.TEMPORARY,
                category = Category.PLACE,
                categorySource = CategorySource.USER,
                memo = "메모",
                version = 3,
            ),
        ).id!!

        service.retry(memberId, itemId)

        val item = items.findById(itemId)!!
        assertEquals(3, item.version)
        assertEquals(Category.PLACE, item.category)
        assertEquals(CategorySource.USER, item.categorySource)
        assertEquals("메모", item.memo)
    }

    @Test
    fun `발행하지 못해도 다시 정리 요청은 받아들인다`() {
        val itemId = failed(ItemFailReason.TEMPORARY)
        queue.publishFailure = IllegalStateException("큐 장애")

        service.retry(memberId, itemId)

        assertEquals(JobStatus.PENDING, jobs.all().last().status)
        assertEquals(ProcessStatus.PENDING, items.findById(itemId)!!.processStatus)
    }

    @Test
    fun `원인이 기록되지 않은 정리 실패는 일시적 오류로 보고 받아들인다`() {
        val itemId = failed(failCode = null)

        service.retry(memberId, itemId)

        assertEquals(ProcessStatus.PENDING, items.findById(itemId)!!.processStatus)
    }

    @Test
    fun `정리 한도로 실패한 날에 다른 이유로 실패한 작업은 실패한 날로 보지 않는다`() {
        val itemId = failed(ItemFailReason.DAILY_LIMIT, failedAt = TODAY_START.minusSeconds(1))
        val other = jobs.create(ProcessingJob.create(itemId, JobType.EMBED, JobReason.MEMO_CHANGED, NOW))!!
        jobs.failUnfinished(other.id!!, "LINK_TIMEOUT", null, NOW)

        service.retry(memberId, itemId)

        assertEquals(ProcessStatus.PENDING, items.findById(itemId)!!.processStatus)
    }

    @Test
    fun `발행 직후 워커가 정리를 시작해도 응답 카드는 정리 전이다`() {
        val itemId = failed(ItemFailReason.TEMPORARY)
        queue.onPublish = { items.updateProcessStatus(itemId, ProcessStatus.PROCESSING, null, NOW) }

        val card = service.retry(memberId, itemId).card

        assertEquals(ImportChip.PENDING, card.chip)
    }

    @Test
    fun `정리 한도로 실패하고 날이 지났으면 받아들인다`() {
        val itemId = failed(ItemFailReason.DAILY_LIMIT, failedAt = TODAY_START.minusSeconds(1))

        service.retry(memberId, itemId)

        assertEquals(ProcessStatus.PENDING, items.findById(itemId)!!.processStatus)
    }

    @Test
    fun `필수 약관에 동의하지 않은 회원은 403 이다`() {
        val notAgreed = members.save(Member.create("회원", null, NOW)).id!!
        val itemId = failed(ItemFailReason.TEMPORARY, owner = notAgreed)

        assertError(AuthError.AUTH_TERMS_AGREEMENT_REQUIRED) { service.retry(notAgreed, itemId) }
    }

    @Test
    fun `외부 AI 전송 동의를 철회한 회원은 403 이다`() {
        val withdrawn = members.save(aiTransferWithdrawnMember()).id!!
        val itemId = failed(ItemFailReason.TEMPORARY, owner = withdrawn)

        assertError(AuthError.AUTH_TERMS_AGREEMENT_REQUIRED) { service.retry(withdrawn, itemId) }
        assertEquals(ProcessStatus.FAILED, items.findById(itemId)!!.processStatus)
    }

    @Test
    fun `없는 저장물은 404 다`() {
        assertError(ItemError.ITEM_NOT_FOUND) { service.retry(memberId, 999) }
    }

    @Test
    fun `다른 회원의 저장물은 404 다`() {
        val other = members.save(agreedMember()).id!!
        val itemId = failed(ItemFailReason.TEMPORARY, owner = other)

        assertError(ItemError.ITEM_NOT_FOUND) { service.retry(memberId, itemId) }
        assertEquals(ProcessStatus.FAILED, items.findById(itemId)!!.processStatus)
    }

    @Test
    fun `지운 저장물은 404 다`() {
        val itemId = items.put(
            savedItem(
                memberId = memberId,
                processStatus = ProcessStatus.FAILED,
                failCode = ItemFailReason.TEMPORARY,
                deletedAt = NOW,
            ),
        ).id!!

        assertError(ItemError.ITEM_NOT_FOUND) { service.retry(memberId, itemId) }
    }

    @Test
    fun `정리 실패가 아니면 409 다`() {
        for (status in listOf(ProcessStatus.PENDING, ProcessStatus.PROCESSING, ProcessStatus.DONE)) {
            val itemId = items.put(savedItem(memberId = memberId, processStatus = status)).id!!

            assertError(ItemError.ITEM_RETRY_NOT_ALLOWED) { service.retry(memberId, itemId) }
        }
        assertTrue(jobs.all().isEmpty())
    }

    @Test
    fun `원문 접근 제한이면 409 다`() {
        val itemId = failed(ItemFailReason.ACCESS_DENIED)

        assertError(ItemError.ITEM_RETRY_NOT_ALLOWED) { service.retry(memberId, itemId) }
        assertEquals(ProcessStatus.FAILED, items.findById(itemId)!!.processStatus)
    }

    @Test
    fun `정리 한도로 실패한 날이면 409 다`() {
        val itemId = failed(ItemFailReason.DAILY_LIMIT, failedAt = TODAY_START)

        assertError(ItemError.ITEM_RETRY_NOT_ALLOWED) { service.retry(memberId, itemId) }
        assertEquals(ProcessStatus.FAILED, items.findById(itemId)!!.processStatus)
    }

    @Test
    fun `정리를 마무리한 메모 변경 벡터 작업이 정리 한도로 실패한 날이면 409 다`() {
        val itemId = failed(
            ItemFailReason.DAILY_LIMIT,
            failedAt = TODAY_START,
            failedJobType = JobType.EMBED,
            failedJobReason = JobReason.MEMO_CHANGED,
        )

        assertError(ItemError.ITEM_RETRY_NOT_ALLOWED) { service.retry(memberId, itemId) }
        assertEquals(ProcessStatus.FAILED, items.findById(itemId)!!.processStatus)
    }

    @Test
    fun `정리 실패인데 진행 중인 정리 작업이 남아 있으면 되돌리지 않고 409 다`() {
        val itemId = failed(ItemFailReason.TEMPORARY)
        jobs.create(ProcessingJob.create(itemId, JobType.ANALYZE, JobReason.INITIAL, NOW))

        assertError(ItemError.ITEM_RETRY_NOT_ALLOWED) { service.retry(memberId, itemId) }
        val item = items.findById(itemId)!!
        assertEquals(ProcessStatus.FAILED, item.processStatus)
        assertEquals(ItemFailReason.TEMPORARY, item.failCode)
    }

    @Test
    fun `정리 실패인데 정리 작업이 실행 중이어도 되돌리지 않고 409 다`() {
        val itemId = failed(ItemFailReason.TEMPORARY)
        val job = jobs.create(ProcessingJob.create(itemId, JobType.ANALYZE, JobReason.INITIAL, NOW))!!
        jobs.start(job.id!!, NOW, NOW)

        assertError(ItemError.ITEM_RETRY_NOT_ALLOWED) { service.retry(memberId, itemId) }
        assertEquals(ProcessStatus.FAILED, items.findById(itemId)!!.processStatus)
        assertEquals(JobStatus.RUNNING, jobs.findById(job.id)!!.status)
    }

    @Test
    fun `이미 받아들인 저장물에 다시 보내면 409 다`() {
        val itemId = failed(ItemFailReason.TEMPORARY)
        service.retry(memberId, itemId)

        assertError(ItemError.ITEM_RETRY_NOT_ALLOWED) { service.retry(memberId, itemId) }
        assertEquals(1, service.limits(memberId).retry.used)
    }

    @Test
    fun `오늘 다시 정리를 다 썼으면 429 이고 저장물은 그대로다`() {
        repeat(2) { service.retry(memberId, failed(ItemFailReason.TEMPORARY)) }
        val itemId = failed(ItemFailReason.TEMPORARY)

        assertError(ItemError.ITEM_RETRY_LIMIT_EXCEEDED) { service.retry(memberId, itemId) }
        assertEquals(ProcessStatus.FAILED, items.findById(itemId)!!.processStatus)
        assertEquals(2, jobs.all().count { it.reason == JobReason.RETRY })
    }

    @Test
    fun `409 와 429 에 함께 걸리면 409 다`() {
        repeat(2) { service.retry(memberId, failed(ItemFailReason.TEMPORARY)) }

        assertError(ItemError.ITEM_RETRY_NOT_ALLOWED) { service.retry(memberId, failed(ItemFailReason.ACCESS_DENIED)) }
        assertError(ItemError.ITEM_RETRY_NOT_ALLOWED) {
            service.retry(memberId, failed(ItemFailReason.DAILY_LIMIT, failedAt = NOW))
        }
    }

    @Test
    fun `어제 받아들인 다시 정리는 오늘 한도에 세지 않는다`() {
        repeat(2) { service.retry(memberId, failed(ItemFailReason.TEMPORARY)) }
        clock.advance(Duration.between(NOW, RESET_AT))

        service.retry(memberId, failed(ItemFailReason.TEMPORARY))

        assertEquals(1, service.limits(memberId).retry.used)
    }

    @Test
    fun `오늘 남은 한도는 받아들인 다시 정리만 센다`() {
        service.retry(memberId, failed(ItemFailReason.TEMPORARY))
        runCatching { service.retry(memberId, failed(ItemFailReason.ACCESS_DENIED)) }

        assertEquals(ItemDailyLimit(1, 2, RESET_AT), service.limits(memberId).retry)
    }

    @Test
    fun `워커가 같은 작업을 다시 시도해도 횟수는 그대로다`() {
        service.retry(memberId, failed(ItemFailReason.TEMPORARY))
        val job = jobs.all().last()
        val attempt = jobs.start(job.id!!, NOW, NOW)!!
        jobs.requeue(job.id!!, attempt, "LLM_UNAVAILABLE", null, NOW)
        jobs.start(job.id!!, NOW, NOW)

        assertEquals(1, service.limits(memberId).retry.used)
    }

    @Test
    fun `다시 동의해 이어 간 정리는 다시 정리 횟수에 세지 않는다`() {
        items.put(savedItem(memberId = memberId, processStatus = ProcessStatus.PENDING))

        service.resumePendingItems(memberId)

        assertEquals(0, service.limits(memberId).retry.used)
    }

    @Test
    fun `상세는 정리 한도로 실패한 날이면 다음 날을 기다린다`() {
        val itemId = failed(ItemFailReason.DAILY_LIMIT, failedAt = TODAY_START)

        assertEquals(ItemRetryState.WAIT_NEXT_DAY, service.detail(memberId, itemId).retry)
    }

    @Test
    fun `탈퇴하고 같은 계정으로 다시 가입해도 오늘 다시 정리 횟수를 이어 센다`() {
        val before = members.signUpAgreed("kakao-1")
        repeat(2) { service.retry(before, failed(ItemFailReason.TEMPORARY, owner = before)) }
        val after = members.withdrawAndSignUpAgain(before)
        val itemId = failed(ItemFailReason.TEMPORARY, owner = after)

        assertError(ItemError.ITEM_RETRY_LIMIT_EXCEEDED) { service.retry(after, itemId) }
        assertEquals(2, service.limits(after).retry.used)
    }

    @Test
    fun `상세는 정리 한도로 실패하고 날이 지났으면 누를 수 있다`() {
        val itemId = failed(ItemFailReason.DAILY_LIMIT, failedAt = TODAY_START.minusSeconds(1))

        assertEquals(ItemRetryState.AVAILABLE, service.detail(memberId, itemId).retry)
    }

    @Test
    fun `정리 한도로 실패한 다음 날 메모 자동 분류가 한도로 실패해도 다시 정리할 수 있다`() {
        val itemId = failed(ItemFailReason.DAILY_LIMIT, failedAt = TODAY_START.minusSeconds(1))
        val classify = jobs.create(
            ProcessingJob.create(itemId, JobType.ANALYZE, JobReason.MEMO_CLASSIFY, TODAY_START),
        )!!
        jobs.failUnfinished(classify.id!!, LlmError.LLM_LIMIT_EXCEEDED.name, null, TODAY_START)

        assertEquals(ItemRetryState.AVAILABLE, service.detail(memberId, itemId).retry)
    }

    @Test
    fun `상세는 오늘 다시 정리를 다 썼으면 누를 수 없다`() {
        repeat(2) { service.retry(memberId, failed(ItemFailReason.TEMPORARY)) }
        val itemId = failed(ItemFailReason.TEMPORARY)

        assertEquals(ItemRetryState.LIMIT_REACHED, service.detail(memberId, itemId).retry)
    }

    @Test
    fun `정리 상태 카드는 정리 한도로 실패한 날이면 다시 정리할 수 없다`() {
        val today = failed(ItemFailReason.DAILY_LIMIT, failedAt = TODAY_START)
        val yesterday = failed(ItemFailReason.DAILY_LIMIT, failedAt = TODAY_START.minusSeconds(1))

        val cards = service.importStatus(memberId, listOf(today, yesterday)).items.associateBy { it.itemId }

        assertFalse(cards.getValue(today).retryable)
        assertTrue(cards.getValue(yesterday).retryable)
    }

    @Test
    fun `정리 상태 카드는 오늘 다시 정리를 다 썼으면 다시 정리할 수 없다`() {
        repeat(2) { service.retry(memberId, failed(ItemFailReason.TEMPORARY)) }
        val itemId = failed(ItemFailReason.TEMPORARY)

        val card = service.importList(memberId, ImportFilter.ALL, cursor = null, size = 20).items.single {
            it.itemId == itemId
        }

        assertFalse(card.retryable)
    }

    /** 정리 실패 저장물. [failedAt] 이 있으면 그 시각에 LLM 사용량 상한으로 실패한 [failedJobType] 작업을 남긴다. */
    private fun failed(
        failCode: ItemFailReason?,
        owner: Long = memberId,
        failedAt: Instant? = null,
        failedJobType: JobType = JobType.ANALYZE,
        failedJobReason: JobReason = JobReason.INITIAL,
    ): Long {
        val itemId = items.put(
            savedItem(memberId = owner, processStatus = ProcessStatus.FAILED, failCode = failCode, category = null),
        ).id!!
        if (failedAt != null) {
            val job = jobs.create(ProcessingJob.create(itemId, failedJobType, failedJobReason, failedAt))!!
            jobs.failUnfinished(job.id!!, LlmError.LLM_LIMIT_EXCEEDED.name, null, failedAt)
        }
        return itemId
    }

    private fun assertError(expected: Any, block: () -> Unit) {
        val error = assertFailsWith<AppException> { block() }
        assertEquals(expected, error.errorCode)
    }

    companion object {
        // 지금은 한국 시간 12/12 12:00 이다.
        private val NOW = Instant.parse("2026-12-12T03:00:00Z")
        private val TODAY_START = Instant.parse("2026-12-11T15:00:00Z")
        private val RESET_AT = Instant.parse("2026-12-12T15:00:00Z")
    }
}
