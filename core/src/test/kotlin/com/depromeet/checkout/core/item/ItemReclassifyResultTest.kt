package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.FixedClock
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
import kotlin.test.assertFalse
import kotlin.test.assertNull

/**
 * 마지막 메모 자동 분류 결과(S-3 `reclassifyResult`)와 시작하고 5분이 지난 분류(spec `be/api-collection.md` 7절 S-3, PRD PROCESS-02).
 */
class ItemReclassifyResultTest {
    private val clock = FixedClock(NOW)
    private val items = FakeSavedItemRepository()
    private val members = FakeMemberRepository()
    private val jobs = FakeProcessingJobRepository { items.findById(it)?.memberId }
    private val service = itemService(items, members, jobs, FakeJobQueue(), clock = clock)
    private val memberId = members.save(agreedMember()).id!!

    @Test
    fun `분류한 적이 없으면 결과가 없다`() {
        val itemId = unclassified()

        assertNull(service.detail(memberId, itemId).reclassifyResult)
    }

    @Test
    fun `분류 중이면 결과가 없다`() {
        val itemId = reclassified()

        val detail = service.detail(memberId, itemId)

        assertEquals(ItemReclassifyState.IN_PROGRESS, detail.reclassify)
        assertNull(detail.reclassifyResult)
    }

    @Test
    fun `끝나지 않은 분류는 시작하고 5분, 시작하지 못했으면 요청하고 1시간이 지나야 분류 중 오류다`() {
        val itemId = reclassified()
        val item = items.findById(itemId)!!
        val member = members.findById(memberId)
        val job = jobs.findById(reclassifyJobId(itemId))!!
        val unfinished = mapOf(
            job.copy(status = JobStatus.PENDING) to ReclassifyTimeLimit.START_LIMIT,
            job.copy(status = JobStatus.QUEUED) to ReclassifyTimeLimit.START_LIMIT,
            job.copy(status = JobStatus.RUNNING, startedAt = NOW) to ReclassifyTimeLimit.LIMIT,
        )

        unfinished.forEach { (job, limit) ->
            assertEquals(
                ReclassifyProgress(inProgress = true, result = null),
                ReclassifyProgress.of(item, job, member, NOW.plus(limit).minusSeconds(1)),
                "${job.status}",
            )
            assertEquals(
                ReclassifyProgress(inProgress = false, result = LastReclassifyResult.ERROR),
                ReclassifyProgress.of(item, job, member, NOW.plus(limit)),
                "${job.status}",
            )
        }
    }

    @Test
    fun `실행 중인 분류도 철회하면 결과 없이 끝날 작업으로 본다`() {
        val itemId = reclassified()
        val jobId = reclassifyJobId(itemId)
        jobs.start(jobId, NOW, NOW)
        withdraw()

        assertEquals(JobStatus.RUNNING, jobs.findById(jobId)!!.status)
        assertNull(service.detail(memberId, itemId).reclassifyResult)
    }

    @Test
    fun `분류가 끝났는데 미분류면 못 찾음이다`() {
        val itemId = reclassified()
        finish(itemId)

        val detail = service.detail(memberId, itemId)

        assertEquals(LastReclassifyResult.NOT_FOUND, detail.reclassifyResult)
        assertEquals(ItemReclassifyState.HIDDEN, detail.reclassify)
    }

    @Test
    fun `분류 작업이 실패했으면 분류 중 오류다`() {
        val itemId = reclassified()
        jobs.failUnfinished(reclassifyJobId(itemId), "LLM_UNAVAILABLE", null, NOW)

        assertEquals(LastReclassifyResult.ERROR, service.detail(memberId, itemId).reclassifyResult)
    }

    @Test
    fun `시작하고 5분이 지나도 끝나지 않았으면 분류 중이 아니고 분류 중 오류다`() {
        val itemId = started()
        clock.advance(Duration.ofMinutes(5))

        val detail = service.detail(memberId, itemId)

        assertEquals(ItemReclassifyState.HIDDEN, detail.reclassify)
        assertEquals(LastReclassifyResult.ERROR, detail.reclassifyResult)
    }

    @Test
    fun `시작하고 5분이 지나면 워커가 기타로 저장하기 전에도 카테고리를 기타로 보인다`() {
        val itemId = started()
        clock.advance(Duration.ofMinutes(5))

        val detail = service.detail(memberId, itemId)

        assertEquals(Category.ETC, detail.category)
        assertNull(items.findById(itemId)!!.category)
    }

    @Test
    fun `분류가 오류로 끝나 기타가 되면 결과는 오류다`() {
        val itemId = reclassified()
        jobs.failUnfinished(reclassifyJobId(itemId), "LLM_UNAVAILABLE", null, NOW)
        items.fallBackToEtc(itemId, NOW)

        val detail = service.detail(memberId, itemId)

        assertEquals(Category.ETC, detail.category)
        assertEquals(LastReclassifyResult.ERROR, detail.reclassifyResult)
        assertEquals(ItemReclassifyState.HIDDEN, detail.reclassify)
    }

    @Test
    fun `분류가 끝나 AI 가 기타를 찾았으면 결과가 없다`() {
        val itemId = reclassified()
        finish(itemId)
        items.put(items.findById(itemId)!!.copy(category = Category.ETC, categorySource = CategorySource.AI))

        val detail = service.detail(memberId, itemId)

        assertEquals(Category.ETC, detail.category)
        assertNull(detail.reclassifyResult)
    }

    @Test
    fun `시작하고 5분이 지나지 않았으면 분류 중이다`() {
        val itemId = reclassified()
        clock.advance(Duration.ofMinutes(5).minusSeconds(1))

        assertEquals(ItemReclassifyState.IN_PROGRESS, service.detail(memberId, itemId).reclassify)
    }

    @Test
    fun `동의 철회로 결과 없이 끝난 분류는 결과가 없다`() {
        val itemId = reclassified()
        jobs.failUnfinished(reclassifyJobId(itemId), ItemJobError.RECLASSIFY_WITHDRAWN.name, null, NOW)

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
    fun `철회한 회원의 분류 중 저장물은 분류 중이 아니고 결과가 없다`() {
        val itemId = reclassified()
        withdraw()

        val detail = service.detail(memberId, itemId)

        assertEquals(ItemReclassifyState.HIDDEN, detail.reclassify)
        assertNull(detail.reclassifyResult)
    }

    @Test
    fun `분류를 요청한 뒤 철회했다가 다시 동의하면 분류 중이 아니고 결과가 없다`() {
        val itemId = reclassified()
        withdraw()
        reagree()

        val detail = service.detail(memberId, itemId)

        assertEquals(ItemReclassifyState.HIDDEN, detail.reclassify)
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
    fun `실행 중에 철회한 뒤 다른 오류로 실패한 분류는 결과가 없다`() {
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
    fun `철회한 회원의 분류 중 저장물은 정리 상태 카드도 분류 중이 아니다`() {
        reclassified()
        withdraw()

        val card = service.importList(memberId, ImportFilter.UNCLASSIFIED, cursor = null, size = 10).items.single()

        assertFalse(card.reclassifying)
        assertNull(card.chip)
    }

    @Test
    fun `5분이 지난 분류가 남아 있어도 메모를 고치면 새로 분류하고 남은 작업은 시간 초과 실패로 끝낸다`() {
        val itemId = started()
        val oldJobId = reclassifyJobId(itemId)
        clock.advance(Duration.ofMinutes(6))

        service.writeMemo(memberId, itemId, "고친 메모")

        val old = jobs.findById(oldJobId)!!
        assertEquals(JobStatus.FAILED, old.status)
        assertEquals(ItemJobError.RECLASSIFY_TIME_LIMIT.name, old.lastErrorCode)
        assertEquals(ItemReclassifyState.IN_PROGRESS, service.detail(memberId, itemId).reclassify)
        assertNull(service.detail(memberId, itemId).reclassifyResult)
    }

    @Test
    fun `5분이 지난 분류를 새 메모가 시간 초과로 끝내면 카테고리를 기타로 둔다`() {
        val itemId = started()
        clock.advance(Duration.ofMinutes(6))

        service.writeMemo(memberId, itemId, "고친 메모")

        val item = items.findById(itemId)!!
        assertEquals(Category.ETC, item.category)
        assertEquals(CategorySource.AI, item.categorySource)
    }

    @Test
    fun `철회로 끝낸 남은 분류는 카테고리를 기타로 두지 않는다`() {
        val itemId = reclassified()
        withdraw()
        reagree()

        service.writeMemo(memberId, itemId, "고친 메모")

        assertNull(items.findById(itemId)!!.category)
    }

    @Test
    fun `철회했다가 다시 동의한 뒤 메모를 고치면 새로 분류하고 남은 작업은 결과 없이 끝낸다`() {
        val itemId = reclassified()
        val oldJobId = reclassifyJobId(itemId)
        withdraw()
        reagree()

        service.writeMemo(memberId, itemId, "고친 메모")

        val old = jobs.findById(oldJobId)!!
        assertEquals(JobStatus.FAILED, old.status)
        assertEquals(ItemJobError.RECLASSIFY_WITHDRAWN.name, old.lastErrorCode)
        assertEquals(ItemReclassifyState.IN_PROGRESS, service.detail(memberId, itemId).reclassify)
    }

    @Test
    fun `5분이 지난 뒤 철회해도 분류 중 오류 그대로다`() {
        val itemId = started()
        clock.advance(Duration.ofMinutes(6))
        withdraw()

        assertEquals(LastReclassifyResult.ERROR, service.detail(memberId, itemId).reclassifyResult)
    }

    @Test
    fun `메모를 고치는 사이 앞 분류가 카테고리를 찾았으면 메모만 저장하고 새로 분류하지 않는다`() {
        val itemId = reclassified()
        clock.advance(Duration.ofMinutes(6))
        jobs.beforeFailUnfinished = { _, _ ->
            jobs.beforeFailUnfinished = null
            finish(itemId)
            items.put(items.findById(itemId)!!.copy(category = Category.PLACE, categorySource = CategorySource.AI))
        }

        val result = service.writeMemo(memberId, itemId, "고친 메모")

        assertEquals(MemoClassification.NONE, result.classification)
        assertEquals("고친 메모" to Category.PLACE, items.findById(itemId)!!.let { it.memo to it.category })
        assertEquals(1, jobs.all().count { it.savedItemId == itemId && it.jobType == JobType.ANALYZE })
    }

    @Test
    fun `5분이 지난 분류 저장물의 정리 상태 카드는 분류 중이 아니다`() {
        started()
        clock.advance(Duration.ofMinutes(5))

        val card = service.importList(memberId, ImportFilter.UNCLASSIFIED, cursor = null, size = 10).items.single()

        assertFalse(card.reclassifying)
        assertNull(card.chip)
    }

    /** 정리가 끝난 미분류 저장물. 저장할 때 쓴 메모가 있고 분류한 적이 없다. */
    private fun unclassified(): Long = items.put(
        savedItem(memberId = memberId, category = null, memo = "메모", memoWrittenAt = SAVED_AT, createdAt = SAVED_AT),
    ).id!!

    private fun reclassified(): Long = unclassified().also { service.writeMemo(memberId, it, "주말에 갈 카페") }

    /** 워커가 [NOW] 에 시작한 분류. 5분은 이때부터 센다. */
    private fun started(): Long = reclassified().also { jobs.start(reclassifyJobId(it), NOW, NOW) }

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
