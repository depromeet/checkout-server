package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.job.FakeJobQueue
import com.depromeet.checkout.core.job.FakeProcessingJobRepository
import com.depromeet.checkout.core.job.JobStatus
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.member.FakeMemberRepository
import com.depromeet.checkout.core.member.TermsAction
import com.depromeet.checkout.core.member.TermsAgreement
import com.depromeet.checkout.core.member.TermsType
import com.depromeet.checkout.core.member.agreedMember
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull

/**
 * 마지막 재분류 결과(S-3 `reclassifyResult`)와 요청하고 5분이 지난 재분류(spec `be/api-collection.md` S-9, PRD PROCESS-02).
 */
class ItemReclassifyResultTest {
    private val clock = FixedClock(NOW)
    private val items = FakeSavedItemRepository()
    private val members = FakeMemberRepository()
    private val jobs = FakeProcessingJobRepository { items.findById(it)?.memberId }
    private val service = itemService(items, members, jobs, FakeJobQueue(), clock = clock)
    private val memberId = members.save(agreedMember()).id!!

    @Test
    fun `재분류한 적이 없으면 결과가 없다`() {
        val itemId = unclassified()

        assertNull(service.detail(memberId, itemId).reclassifyResult)
    }

    @Test
    fun `재분류 중이면 결과가 없다`() {
        val itemId = reclassified()

        val detail = service.detail(memberId, itemId)

        assertEquals(ItemReclassifyState.IN_PROGRESS, detail.reclassify)
        assertNull(detail.reclassifyResult)
    }

    @Test
    fun `대기 중이든 실행 중이든 끝나지 않은 재분류는 재분류 중이고 5분이 지나면 분류 중 오류다`() {
        val itemId = reclassified()
        val item = items.findById(itemId)!!
        val member = members.findById(memberId)
        val job = jobs.findById(reclassifyJobId(itemId))!!

        listOf(JobStatus.PENDING, JobStatus.QUEUED, JobStatus.RUNNING).forEach { status ->
            val unfinished = job.copy(status = status)
            assertEquals(
                ReclassifyProgress(inProgress = true, result = null),
                ReclassifyProgress.of(item, unfinished, member, NOW),
                "$status",
            )
            assertEquals(
                ReclassifyProgress(inProgress = false, result = LastReclassifyResult.ERROR),
                ReclassifyProgress.of(item, unfinished, member, NOW.plus(ReclassifyTimeLimit.LIMIT)),
                "$status",
            )
            assertEquals(
                NOW.plus(ReclassifyTimeLimit.LIMIT),
                ReclassifyTimeLimit.lastClassifiedAt(unfinished, member, NOW),
                "$status",
            )
        }
    }

    @Test
    fun `실행 중인 재분류도 철회하면 결과 없이 끝날 작업으로 본다`() {
        val itemId = reclassified()
        val jobId = reclassifyJobId(itemId)
        jobs.start(jobId, NOW, NOW)
        withdraw()

        val job = jobs.findById(jobId)!!
        assertEquals(JobStatus.RUNNING, job.status)
        assertEquals(true, ReclassifyTimeLimit.endedByWithdrawal(job, members.findById(memberId), NOW))
        assertNull(service.detail(memberId, itemId).reclassifyResult)
    }

    @Test
    fun `재분류가 끝났는데 미분류면 못 찾음이고 메모를 고치기 전에는 다시 요청할 수 없다`() {
        val itemId = reclassified()
        finish(itemId)

        val detail = service.detail(memberId, itemId)

        assertEquals(LastReclassifyResult.NOT_FOUND, detail.reclassifyResult)
        assertEquals(ItemReclassifyState.MEMO_NOT_CHANGED, detail.reclassify)
    }

    @Test
    fun `재분류 작업이 실패했으면 분류 중 오류다`() {
        val itemId = reclassified()
        jobs.failUnfinished(reclassifyJobId(itemId), "LLM_UNAVAILABLE", null, NOW)

        assertEquals(LastReclassifyResult.ERROR, service.detail(memberId, itemId).reclassifyResult)
    }

    @Test
    fun `요청하고 5분이 지나도 끝나지 않았으면 재분류 중이 아니고 분류 중 오류다`() {
        val itemId = reclassified()
        clock.advance(Duration.ofMinutes(5))

        val detail = service.detail(memberId, itemId)

        assertEquals(ItemReclassifyState.MEMO_NOT_CHANGED, detail.reclassify)
        assertEquals(LastReclassifyResult.ERROR, detail.reclassifyResult)
    }

    @Test
    fun `요청하고 5분이 지나면 워커가 기타로 저장하기 전에도 카테고리를 기타로 보인다`() {
        val itemId = reclassified()
        clock.advance(Duration.ofMinutes(5))

        val detail = service.detail(memberId, itemId)

        assertEquals(Category.ETC, detail.category)
        assertNull(items.findById(itemId)!!.category)
    }

    @Test
    fun `재분류가 오류로 끝나 기타가 되면 결과는 오류이고 메모를 고치기 전에는 다시 요청할 수 없다`() {
        val itemId = reclassified()
        jobs.failUnfinished(reclassifyJobId(itemId), "LLM_UNAVAILABLE", null, NOW)
        items.fallBackToEtc(itemId, NOW)

        val detail = service.detail(memberId, itemId)

        assertEquals(Category.ETC, detail.category)
        assertEquals(LastReclassifyResult.ERROR, detail.reclassifyResult)
        assertEquals(ItemReclassifyState.MEMO_NOT_CHANGED, detail.reclassify)
    }

    @Test
    fun `재분류가 끝나 AI 가 기타를 찾았으면 결과가 없다`() {
        val itemId = reclassified()
        finish(itemId)
        items.put(items.findById(itemId)!!.copy(category = Category.ETC, categorySource = CategorySource.AI))

        val detail = service.detail(memberId, itemId)

        assertEquals(Category.ETC, detail.category)
        assertNull(detail.reclassifyResult)
    }

    @Test
    fun `요청하고 5분이 지나지 않았으면 재분류 중이다`() {
        val itemId = reclassified()
        clock.advance(Duration.ofMinutes(5).minusSeconds(1))

        assertEquals(ItemReclassifyState.IN_PROGRESS, service.detail(memberId, itemId).reclassify)
    }

    @Test
    fun `동의 철회로 결과 없이 끝난 재분류는 결과가 없다`() {
        val itemId = reclassified()
        jobs.failUnfinished(reclassifyJobId(itemId), AnalyzeJobHandler.ERROR_RECLASSIFY_WITHDRAWN, null, NOW)

        assertNull(service.detail(memberId, itemId).reclassifyResult)
    }

    @Test
    fun `카테고리를 찾았으면 결과가 없다`() {
        val itemId = reclassified()
        finish(itemId)
        items.put(items.findById(itemId)!!.copy(category = Category.PLACE, categorySource = CategorySource.AI))

        assertNull(service.detail(memberId, itemId).reclassifyResult)
    }

    @Test
    fun `못 찾은 뒤 카테고리를 직접 고르면 결과가 없다`() {
        val itemId = reclassified()
        finish(itemId)

        service.chooseCategory(memberId, itemId, Category.PLACE)

        assertNull(service.detail(memberId, itemId).reclassifyResult)
    }

    @Test
    fun `철회한 회원의 재분류 중 저장물은 재분류 중이 아니고 결과가 없다`() {
        val itemId = reclassified()
        withdraw()

        val detail = service.detail(memberId, itemId)

        assertEquals(ItemReclassifyState.AVAILABLE, detail.reclassify)
        assertNull(detail.reclassifyResult)
    }

    @Test
    fun `재분류를 요청한 뒤 철회했다가 다시 동의하면 재분류 중이 아니고 결과가 없다`() {
        val itemId = reclassified()
        withdraw()
        reagree()

        val detail = service.detail(memberId, itemId)

        assertEquals(ItemReclassifyState.AVAILABLE, detail.reclassify)
        assertNull(detail.reclassifyResult)
    }

    @Test
    fun `철회한 뒤 5분이 지나도 분류 중 오류가 아니고 결과가 없다`() {
        val itemId = reclassified()
        withdraw()
        clock.advance(Duration.ofMinutes(6))

        assertNull(service.detail(memberId, itemId).reclassifyResult)
    }

    @Test
    fun `못 찾음으로 끝난 뒤 철회해도 못 찾음 그대로다`() {
        val itemId = reclassified()
        finish(itemId)
        withdraw()

        assertEquals(LastReclassifyResult.NOT_FOUND, service.detail(memberId, itemId).reclassifyResult)
    }

    @Test
    fun `실행 중에 철회한 뒤 다른 오류로 실패한 재분류는 결과가 없다`() {
        val itemId = reclassified()
        clock.advance(Duration.ofSeconds(10))
        withdraw()
        clock.advance(Duration.ofSeconds(10))
        jobs.failUnfinished(reclassifyJobId(itemId), "LLM_LIMIT_EXCEEDED", null, clock.instant())

        assertNull(service.detail(memberId, itemId).reclassifyResult)
    }

    @Test
    fun `오류로 실패한 뒤 철회해도 분류 중 오류 그대로다`() {
        val itemId = reclassified()
        clock.advance(Duration.ofSeconds(10))
        jobs.failUnfinished(reclassifyJobId(itemId), "LLM_LIMIT_EXCEEDED", null, clock.instant())
        clock.advance(Duration.ofSeconds(10))
        withdraw()

        assertEquals(LastReclassifyResult.ERROR, service.detail(memberId, itemId).reclassifyResult)
    }

    @Test
    fun `철회한 회원의 재분류 중 저장물은 정리 상태 카드도 재분류 중이 아니다`() {
        reclassified()
        withdraw()

        val card = service.importList(memberId, ImportFilter.UNCLASSIFIED, cursor = null, size = 10).items.single()

        assertFalse(card.reclassifying)
        assertNull(card.chip)
    }

    @Test
    fun `5분이 지난 재분류가 남아 있어도 메모를 고치면 새 재분류를 받아들이고 남은 작업은 시간 초과 실패로 끝낸다`() {
        val itemId = reclassified()
        val oldJobId = reclassifyJobId(itemId)
        clock.advance(Duration.ofMinutes(6))
        service.writeMemo(memberId, itemId, "고친 메모")

        service.reclassify(memberId, itemId)

        val old = jobs.findById(oldJobId)!!
        assertEquals(JobStatus.FAILED, old.status)
        assertEquals(AnalyzeJobHandler.ERROR_RECLASSIFY_TIME_LIMIT, old.lastErrorCode)
        assertEquals(ItemReclassifyState.IN_PROGRESS, service.detail(memberId, itemId).reclassify)
        assertNull(service.detail(memberId, itemId).reclassifyResult)
    }

    @Test
    fun `5분이 지난 재분류를 새 재분류 요청이 시간 초과로 끝내면 카테고리를 기타로 둔다`() {
        val itemId = reclassified()
        clock.advance(Duration.ofMinutes(6))
        service.writeMemo(memberId, itemId, "고친 메모")

        service.reclassify(memberId, itemId)

        val item = items.findById(itemId)!!
        assertEquals(Category.ETC, item.category)
        assertEquals(CategorySource.AI, item.categorySource)
    }

    @Test
    fun `철회로 끝낸 남은 재분류는 카테고리를 기타로 두지 않는다`() {
        val itemId = reclassified()
        withdraw()
        reagree()

        service.reclassify(memberId, itemId)

        assertNull(items.findById(itemId)!!.category)
    }

    @Test
    fun `철회했다가 다시 동의한 뒤 재분류를 다시 요청하면 받아들이고 남은 작업은 결과 없이 끝낸다`() {
        val itemId = reclassified()
        val oldJobId = reclassifyJobId(itemId)
        withdraw()
        reagree()

        service.reclassify(memberId, itemId)

        val old = jobs.findById(oldJobId)!!
        assertEquals(JobStatus.FAILED, old.status)
        assertEquals(AnalyzeJobHandler.ERROR_RECLASSIFY_WITHDRAWN, old.lastErrorCode)
        assertEquals(ItemReclassifyState.IN_PROGRESS, service.detail(memberId, itemId).reclassify)
    }

    @Test
    fun `5분이 지난 뒤 철회해도 분류 중 오류 그대로다`() {
        val itemId = reclassified()
        clock.advance(Duration.ofMinutes(6))
        withdraw()

        assertEquals(LastReclassifyResult.ERROR, service.detail(memberId, itemId).reclassifyResult)
    }

    @Test
    fun `끝내려던 재분류 작업이 그사이 카테고리를 찾았으면 409 이고 새 작업을 넣지 않는다`() {
        val itemId = reclassified()
        clock.advance(Duration.ofMinutes(6))
        service.writeMemo(memberId, itemId, "고친 메모")
        jobs.beforeFailUnfinished = { id, _ ->
            finish(itemId)
            items.put(items.findById(itemId)!!.copy(category = Category.PLACE, categorySource = CategorySource.AI))
        }

        val error = assertFailsWith<AppException> { service.reclassify(memberId, itemId) }

        assertEquals(ItemError.ITEM_RECLASSIFY_NOT_ALLOWED, error.errorCode)
        assertEquals(1, jobs.all().count { it.savedItemId == itemId && it.jobType == JobType.ANALYZE })
    }

    @Test
    fun `끝내려던 재분류 작업이 그사이 못 찾고 끝났으면 새 재분류를 받아들인다`() {
        val itemId = reclassified()
        clock.advance(Duration.ofMinutes(6))
        service.writeMemo(memberId, itemId, "고친 메모")
        jobs.beforeFailUnfinished = { _, _ -> finish(itemId) }

        service.reclassify(memberId, itemId)

        assertEquals(2, jobs.all().count { it.savedItemId == itemId && it.jobType == JobType.ANALYZE })
        assertEquals(ItemReclassifyState.IN_PROGRESS, service.detail(memberId, itemId).reclassify)
    }

    @Test
    fun `5분이 지난 재분류 저장물의 정리 상태 카드는 재분류 중이 아니다`() {
        reclassified()
        clock.advance(Duration.ofMinutes(5))

        val card = service.importList(memberId, ImportFilter.UNCLASSIFIED, cursor = null, size = 10).items.single()

        assertFalse(card.reclassifying)
        assertNull(card.chip)
    }

    @Test
    fun `5분이 지난 뒤 메모를 고쳤으면 워커가 그 재분류를 늦게 실패로 끝내도 다시 요청할 수 있다`() {
        val itemId = reclassified()
        clock.advance(Duration.ofMinutes(6))
        service.writeMemo(memberId, itemId, "고친 메모")
        clock.advance(Duration.ofSeconds(30))
        jobs.failUnfinished(
            reclassifyJobId(itemId),
            AnalyzeJobHandler.ERROR_RECLASSIFY_TIME_LIMIT,
            null,
            clock.instant(),
        )
        items.fallBackToEtc(itemId, clock.instant())

        val detail = service.detail(memberId, itemId)

        assertEquals(ItemReclassifyState.AVAILABLE, detail.reclassify)
        assertEquals(ItemReclassifyState.IN_PROGRESS, service.reclassify(memberId, itemId).reclassify)
    }

    /** 정리가 끝난 미분류 저장물. 저장할 때 쓴 메모가 있고 분류한 적이 없어 재분류를 요청할 수 있다. */
    private fun unclassified(): Long = items.put(
        savedItem(memberId = memberId, category = null, memo = "메모", memoWrittenAt = SAVED_AT, createdAt = SAVED_AT),
    ).id!!

    private fun reclassified(): Long = unclassified().also { service.reclassify(memberId, it) }

    private fun reclassifyJobId(itemId: Long): Long = jobs.findLatestAnalyze(itemId)!!.id!!

    private fun finish(itemId: Long) {
        val jobId = reclassifyJobId(itemId)
        val attempt = jobs.start(jobId, clock.instant(), clock.instant())!!
        jobs.complete(jobId, attempt, clock.instant())
    }

    private fun withdraw() {
        members.appendTermsAgreements(
            memberId,
            listOf(
                TermsAgreement(
                    TermsType.AI_TRANSFER,
                    TermsType.AI_TRANSFER.currentVersion,
                    TermsAction.WITHDRAWN,
                    clock.instant(),
                ),
            ),
            clock.instant(),
        )
    }

    private fun reagree() {
        clock.advance(Duration.ofSeconds(1))
        members.appendTermsAgreements(
            memberId,
            listOf(
                TermsAgreement(
                    TermsType.AI_TRANSFER,
                    TermsType.AI_TRANSFER.currentVersion,
                    TermsAction.AGREED,
                    clock.instant(),
                ),
            ),
            clock.instant(),
        )
    }

    companion object {
        private val NOW = Instant.parse("2026-12-12T03:00:00Z")
        private val SAVED_AT = Instant.parse("2026-12-01T00:00:00Z")
    }
}
