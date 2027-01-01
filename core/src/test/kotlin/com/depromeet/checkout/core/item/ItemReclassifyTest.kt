package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.job.FakeJobQueue
import com.depromeet.checkout.core.job.FakeProcessingJobRepository
import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobStatus
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.member.AuthError
import com.depromeet.checkout.core.member.FakeMemberRepository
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

/** 재분류 요청(S-9). 정리가 끝난 미분류 저장물의 카테고리를 ANALYZE(`CATEGORY_CHANGED`) 작업으로 다시 고른다. */
class ItemReclassifyTest {
    private val clock = FixedClock(NOW)
    private val items = FakeSavedItemRepository()
    private val members = FakeMemberRepository()
    private val jobs = FakeProcessingJobRepository { items.findById(it)?.memberId }
    private val queue = FakeJobQueue()
    private val settings =
        ItemLimitSettings(linkWeekly = 20, retryDaily = 5, reclassifyDaily = 2, imageWeekly = 50, imageBatch = 20)
    private val service = itemService(items, members, jobs, queue, settings, clock = clock)
    private val memberId = members.save(agreedMember()).id!!

    @Test
    fun `정리가 끝난 미분류 저장물이면 재분류 작업을 만들어 발행하고 재분류 중을 준다`() {
        val itemId = unclassified()

        val result = service.reclassify(memberId, itemId)

        val job = jobs.all().single()
        assertEquals(
            Triple(itemId, JobType.ANALYZE, JobReason.CATEGORY_CHANGED),
            Triple(job.savedItemId, job.jobType, job.reason),
        )
        assertEquals(JobStatus.QUEUED, job.status)
        assertEquals(listOf(job.id), queue.published)
        assertEquals(ItemReclassifyState.IN_PROGRESS, result.reclassify)
        assertEquals(ItemDailyLimit(1, 2, RESET_AT), result.limit)
    }

    @Test
    fun `재분류 중에도 처리 상태는 정리 완료 그대로다`() {
        val itemId = unclassified()

        service.reclassify(memberId, itemId)

        assertEquals(ProcessStatus.DONE, items.findById(itemId)!!.processStatus)
    }

    @Test
    fun `발행하지 못해도 재분류 요청은 받아들인다`() {
        val itemId = unclassified()
        queue.publishFailure = IllegalStateException("큐 장애")

        val result = service.reclassify(memberId, itemId)

        assertEquals(ItemReclassifyState.IN_PROGRESS, result.reclassify)
        assertEquals(JobStatus.PENDING, jobs.all().single().status)
    }

    @Test
    fun `외부 AI 전송 동의를 철회한 회원은 저장물이 없어도 403 이다`() {
        val withdrawn = members.save(aiTransferWithdrawnMember()).id!!

        val error = assertFailsWith<AppException> { service.reclassify(withdrawn, 999) }

        assertEquals(AuthError.AUTH_TERMS_AGREEMENT_REQUIRED, error.errorCode)
    }

    @Test
    fun `없는 저장물은 404 다`() {
        val error = assertFailsWith<AppException> { service.reclassify(memberId, 999) }

        assertEquals(ItemError.ITEM_NOT_FOUND, error.errorCode)
    }

    @Test
    fun `다른 회원의 저장물이나 지운 저장물은 404 다`() {
        val others = items.put(savedItem(memberId = memberId + 100, category = null)).id!!
        val deleted = items.put(savedItem(memberId = memberId, category = null, deletedAt = NOW)).id!!

        listOf(others, deleted).forEach {
            val error = assertFailsWith<AppException> { service.reclassify(memberId, it) }
            assertEquals(ItemError.ITEM_NOT_FOUND, error.errorCode)
        }
    }

    @Test
    fun `정리가 끝나지 않았거나 실패했거나 카테고리가 있으면 409 다`() {
        val notAllowed = listOf(
            savedItem(memberId = memberId, processStatus = ProcessStatus.PENDING, category = null),
            savedItem(memberId = memberId, processStatus = ProcessStatus.PROCESSING, category = null),
            savedItem(memberId = memberId, processStatus = ProcessStatus.FAILED, category = null),
            savedItem(memberId = memberId, category = Category.PLACE),
            savedItem(memberId = memberId, category = Category.PLACE, categorySource = CategorySource.USER),
        ).map { items.put(it).id!! }

        notAllowed.forEach {
            val error = assertFailsWith<AppException> { service.reclassify(memberId, it) }
            assertEquals(ItemError.ITEM_RECLASSIFY_NOT_ALLOWED, error.errorCode)
        }
        assertTrue(jobs.all().isEmpty())
    }

    @Test
    fun `이미 재분류 중이면 409 이고 횟수를 쓰지 않는다`() {
        val itemId = unclassified()
        service.reclassify(memberId, itemId)

        val error = assertFailsWith<AppException> { service.reclassify(memberId, itemId) }

        assertEquals(ItemError.ITEM_RECLASSIFY_NOT_ALLOWED, error.errorCode)
        assertEquals(1, service.limits(memberId).reclassify.used)
    }

    @Test
    fun `탈퇴하고 같은 계정으로 다시 가입해도 오늘 재분류 횟수를 이어 센다`() {
        val before = members.signUpAgreed("kakao-1")
        repeat(2) { service.reclassify(before, unclassified(owner = before)) }
        val after = members.withdrawAndSignUpAgain(before)

        val error = assertFailsWith<AppException> { service.reclassify(after, unclassified(owner = after)) }

        assertEquals(ItemError.ITEM_RECLASSIFY_LIMIT_EXCEEDED, error.errorCode)
        assertEquals(2, service.limits(after).reclassify.used)
    }

    @Test
    fun `오늘 재분류를 다 썼으면 429 다`() {
        service.reclassify(memberId, unclassified())
        service.reclassify(memberId, unclassified())

        val error = assertFailsWith<AppException> { service.reclassify(memberId, unclassified()) }

        assertEquals(ItemError.ITEM_RECLASSIFY_LIMIT_EXCEEDED, error.errorCode)
        assertEquals(2, jobs.all().size)
    }

    @Test
    fun `어제 쓴 재분류는 오늘 횟수에 세지 않는다`() {
        jobs.create(ProcessingJob.create(unclassified(), JobType.ANALYZE, JobReason.CATEGORY_CHANGED, YESTERDAY))

        val result = service.reclassify(memberId, unclassified())

        assertEquals(1, result.limit.used)
        assertEquals(1, service.limits(memberId).reclassify.used)
    }

    @Test
    fun `재분류가 끝난 뒤 메모를 고치지 않았으면 409 이고 횟수를 쓰지 않는다`() {
        val itemId = unclassified()
        service.reclassify(memberId, itemId)
        finishLatestJob(itemId)
        clock.advance(Duration.ofMinutes(1))

        val error = assertFailsWith<AppException> { service.reclassify(memberId, itemId) }

        assertEquals(ItemError.ITEM_RECLASSIFY_NOT_ALLOWED, error.errorCode)
        assertEquals(1, service.limits(memberId).reclassify.used)
    }

    @Test
    fun `재분류가 끝나 카테고리를 찾지 못한 저장물은 메모를 고치면 다시 요청할 수 있고 한 번 더 센다`() {
        val itemId = unclassified()
        service.reclassify(memberId, itemId)
        finishLatestJob(itemId)
        clock.advance(Duration.ofMinutes(1))
        service.writeMemo(memberId, itemId, "고친 메모")

        val result = service.reclassify(memberId, itemId)

        assertEquals(2, result.limit.used)
    }

    @Test
    fun `메모가 없는 미분류 저장물은 409 다`() {
        val itemId = items.put(savedItem(memberId = memberId, category = null, createdAt = SAVED_AT)).id!!

        val error = assertFailsWith<AppException> { service.reclassify(memberId, itemId) }

        assertEquals(ItemError.ITEM_RECLASSIFY_NOT_ALLOWED, error.errorCode)
    }

    @Test
    fun `정리가 끝난 뒤 메모를 고친 AI 기타 저장물은 재분류를 받는다`() {
        val itemId = items.put(savedItem(memberId = memberId, category = Category.ETC, createdAt = SAVED_AT)).id!!
        jobs.create(ProcessingJob.create(itemId, JobType.ANALYZE, JobReason.INITIAL, SAVED_AT))
        finishLatestJob(itemId)
        clock.advance(Duration.ofMinutes(1))
        service.writeMemo(memberId, itemId, "고친 메모")

        val result = service.reclassify(memberId, itemId)

        assertEquals(ItemReclassifyState.IN_PROGRESS, result.reclassify)
    }

    @Test
    fun `마지막 분류 뒤에 메모를 고치지 않은 미분류 저장물의 상세는 메모를 고쳐야 재분류할 수 있다`() {
        val itemId = unclassified()
        service.reclassify(memberId, itemId)
        finishLatestJob(itemId)

        val detail = service.detail(memberId, itemId)

        assertEquals(ItemReclassifyState.MEMO_NOT_CHANGED, detail.reclassify)
    }

    @Test
    fun `재분류 중인 저장물의 상세는 재분류 버튼이 분류 중이다`() {
        val itemId = unclassified()
        service.reclassify(memberId, itemId)

        val detail = service.detail(memberId, itemId)

        assertEquals(ItemReclassifyState.IN_PROGRESS, detail.reclassify)
        assertEquals(ProcessStatus.DONE, detail.processStatus)
    }

    @Test
    fun `오늘 재분류를 다 썼으면 다른 미분류 저장물의 상세는 재분류 버튼이 한도에 걸린다`() {
        val done = unclassified()
        service.reclassify(memberId, unclassified())
        service.reclassify(memberId, unclassified())
        jobs.all().forEach { jobs.failUnfinished(it.id!!, "TEST", null, NOW) }

        val detail = service.detail(memberId, done)

        assertEquals(ItemReclassifyState.LIMIT_REACHED, detail.reclassify)
    }

    @Test
    fun `오늘 남은 한도에 오늘 받아들인 재분류 수를 준다`() {
        service.reclassify(memberId, unclassified())

        val limits = service.limits(memberId)

        assertEquals(ItemDailyLimit(1, 2, RESET_AT), limits.reclassify)
    }

    @Test
    fun `재분류 중인 저장물의 정리 상태 카드는 정리 중 칩과 재분류 중이고 요청한 시각부터 센다`() {
        val itemId = unclassified()
        service.reclassify(memberId, itemId)

        val card = service.importList(memberId, ImportFilter.UNCLASSIFIED, cursor = null, size = 10).items.single()

        assertEquals(ImportChip.PROCESSING, card.chip)
        assertTrue(card.reclassifying)
        assertEquals(NOW, card.requestedAt)
        assertEquals(SAVED_AT, card.savedAt)
    }

    @Test
    fun `재분류 중이 아닌 미분류 저장물의 정리 상태 카드는 칩이 없고 저장한 시각부터 센다`() {
        unclassified()

        val card = service.importList(memberId, ImportFilter.UNCLASSIFIED, cursor = null, size = 10).items.single()

        assertNull(card.chip)
        assertFalse(card.reclassifying)
        assertEquals(SAVED_AT, card.requestedAt)
    }

    @Test
    fun `정리 상태 확인에서 재분류 중인 저장물은 재분류 중 카드로 준다`() {
        val itemId = unclassified()
        service.reclassify(memberId, itemId)

        val status = service.importStatus(memberId, listOf(itemId))

        assertTrue(status.items.single().reclassifying)
        assertEquals(ImportChip.PROCESSING, status.items.single().chip)
    }

    @Test
    fun `재분류 중에 카테고리를 직접 고르면 정리 상태 카드도 재분류 중이 아니다`() {
        val itemId = service.save(memberId, "https://example.com/chosen", null).card.itemId
        jobs.all().forEach { jobs.failUnfinished(it.id!!, "TEST", null, NOW) }
        items.updateProcessStatus(itemId, ProcessStatus.DONE, null, NOW)
        clock.advance(Duration.ofMinutes(1))
        service.writeMemo(memberId, itemId, "메모")
        service.reclassify(memberId, itemId)
        service.chooseCategory(memberId, itemId, Category.PLACE)

        val card = service.save(memberId, "https://example.com/chosen", null).card

        assertFalse(card.reclassifying)
        assertNull(card.chip)
        assertEquals(ItemReclassifyState.HIDDEN, service.detail(memberId, itemId).reclassify)
    }

    /** 정리가 끝난 미분류 저장물. 저장할 때 쓴 메모가 있고 분류한 적이 없어 재분류를 요청할 수 있다. */
    private fun unclassified(owner: Long = memberId): Long = items.put(
        savedItem(memberId = owner, category = null, memo = "메모", memoWrittenAt = SAVED_AT, createdAt = SAVED_AT),
    ).id!!

    private fun finishLatestJob(itemId: Long) {
        val jobId = jobs.findLatestAnalyze(itemId)!!.id!!
        val attempt = jobs.start(jobId, clock.instant(), clock.instant())!!
        jobs.complete(jobId, attempt, clock.instant())
    }

    companion object {
        private val NOW = Instant.parse("2026-12-12T03:00:00Z")
        private val SAVED_AT = Instant.parse("2026-12-01T00:00:00Z")
        private val YESTERDAY = Instant.parse("2026-12-11T14:59:59Z")

        /** NOW 의 다음 한국 시간 자정. */
        private val RESET_AT = Instant.parse("2026-12-12T15:00:00Z")
    }
}
