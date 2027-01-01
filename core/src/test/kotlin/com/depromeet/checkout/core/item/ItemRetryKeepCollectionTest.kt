package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.job.FakeJobQueue
import com.depromeet.checkout.core.job.FakeProcessingJobRepository
import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobStatus
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.job.ProcessingJob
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
import kotlin.test.assertTrue

/**
 * 카테고리가 있는 정리 실패 저장물의 다시 정리(I-3, spec `be/api-import.md` I-3 · `be/api-collection.md` S-3 `retry`).
 * 정리 실패 그대로 컬렉션에 남고, 다시 정리 작업(정리 · 벡터)이 진행 중이면 상세 `retry` 가 `IN_PROGRESS` 다.
 */
class ItemRetryKeepCollectionTest {
    private val clock = FixedClock(NOW)
    private val items = FakeSavedItemRepository()
    private val members = FakeMemberRepository()
    private val jobs = FakeProcessingJobRepository { items.findById(it)?.memberId }
    private val queue = FakeJobQueue()
    private val settings =
        ItemLimitSettings(linkWeekly = 20, retryDaily = 5, reclassifyDaily = 5, imageWeekly = 50, imageBatch = 20)
    private val service = itemService(items, members, jobs, queue, settings, clock = clock)
    private val memberId = members.save(agreedMember()).id!!

    @Test
    fun `카테고리가 있으면 정리 실패 그대로 두고 다시 정리 작업을 만들어 발행한다`() {
        val itemId = failedWithCategory()

        val result = service.retry(memberId, itemId)

        val item = items.findById(itemId)!!
        assertEquals(ProcessStatus.FAILED, item.processStatus)
        assertEquals(ItemFailReason.TEMPORARY, item.failCode)
        val job = jobs.all().single()
        assertEquals(Pair(JobType.ANALYZE, JobReason.RETRY), Pair(job.jobType, job.reason))
        assertEquals(listOf(job.id), queue.published)
        assertEquals(1, result.retryLimit.used)
    }

    @Test
    fun `카테고리가 있으면 응답 카드는 정리 실패 칩이고 다시 정리할 수 없다`() {
        val itemId = failedWithCategory()

        val card = service.retry(memberId, itemId).card

        assertEquals(ImportChip.FAILED, card.chip)
        assertFalse(card.retryable)
    }

    @Test
    fun `다시 정리하는 동안 컬렉션에 남고 정리 상태 목록에는 나오지 않는다`() {
        val itemId = failedWithCategory()

        service.retry(memberId, itemId)

        assertTrue(service.list(memberId, ItemFilter.ALL, cursor = null, size = 20).items.any { it.itemId == itemId })
        assertTrue(
            service.importList(memberId, ImportFilter.ALL, cursor = null, size = 20).items.none {
                it.itemId ==
                    itemId
            },
        )
    }

    @Test
    fun `다시 정리하는 동안 상세의 다시 정리 버튼은 로딩이다`() {
        val itemId = failedWithCategory()

        service.retry(memberId, itemId)

        assertEquals(ItemRetryState.IN_PROGRESS, service.detail(memberId, itemId).retry)
        assertEquals(ProcessStatus.FAILED, service.detail(memberId, itemId).processStatus)
    }

    @Test
    fun `다시 정리의 벡터 작업이 진행 중이어도 다시 정리하는 중이다`() {
        val itemId = failedWithCategory()
        jobs.create(ProcessingJob.create(itemId, JobType.EMBED, JobReason.RETRY, NOW))

        assertEquals(ItemRetryState.IN_PROGRESS, service.detail(memberId, itemId).retry)
        assertError(ItemError.ITEM_RETRY_NOT_ALLOWED) { service.retry(memberId, itemId) }
    }

    @Test
    fun `다시 정리하는 중에 다시 보내면 409 이고 횟수를 세지 않는다`() {
        val itemId = failedWithCategory()
        service.retry(memberId, itemId)

        assertError(ItemError.ITEM_RETRY_NOT_ALLOWED) { service.retry(memberId, itemId) }
        assertEquals(1, service.limits(memberId).retry.used)
    }

    @Test
    fun `다시 정리하는 중에 동의를 철회하면 다시 정리하는 중이 아니다`() {
        val itemId = failedWithCategory()
        service.retry(memberId, itemId)

        withdraw()

        assertEquals(ItemRetryState.AVAILABLE, service.detail(memberId, itemId).retry)
    }

    @Test
    fun `철회했다가 다시 동의하면 이어 가지 않고 남은 다시 정리를 끝낸 뒤 새로 받는다`() {
        val itemId = failedWithCategory()
        service.retry(memberId, itemId)
        val first = jobs.all().single()
        withdraw()
        reagree()

        assertEquals(ItemRetryState.AVAILABLE, service.detail(memberId, itemId).retry)
        service.retry(memberId, itemId)

        assertEquals(JobStatus.FAILED, jobs.findById(first.id!!)!!.status)
        assertEquals(ItemJobError.RETRY_WITHDRAWN.name, jobs.findById(first.id!!)!!.lastErrorCode)
        assertEquals(2, service.limits(memberId).retry.used)
        assertEquals(ItemRetryState.IN_PROGRESS, service.detail(memberId, itemId).retry)
    }

    @Test
    fun `철회 뒤 남은 다시 정리를 끝내려는데 워커가 먼저 결과 없이 끝냈어도 정리 실패 그대로면 새로 받는다`() {
        val itemId = failedWithCategory()
        service.retry(memberId, itemId)
        withdraw()
        reagree()
        jobs.beforeFailUnfinished = { id, now -> endByWorker(id, now) }

        service.retry(memberId, itemId)

        assertEquals(2, jobs.all().count { it.jobType == JobType.ANALYZE && it.reason == JobReason.RETRY })
        assertEquals(2, service.limits(memberId).retry.used)
        assertEquals(ItemRetryState.IN_PROGRESS, service.detail(memberId, itemId).retry)
    }

    @Test
    fun `철회 뒤 남은 다시 정리를 끝내려는데 워커가 먼저 끝내 정리 실패에서 벗어났으면 409 이고 새 작업을 넣지 않는다`() {
        val itemId = failedWithCategory()
        service.retry(memberId, itemId)
        withdraw()
        reagree()
        jobs.beforeFailUnfinished = { id, now ->
            endByWorker(id, now)
            items.put(items.findById(itemId)!!.copy(processStatus = ProcessStatus.DONE, failCode = null))
        }

        assertError(ItemError.ITEM_RETRY_NOT_ALLOWED) { service.retry(memberId, itemId) }

        assertEquals(1, jobs.all().count { it.jobType == JobType.ANALYZE })
        assertEquals(1, service.limits(memberId).retry.used)
    }

    @Test
    fun `다시 정리 작업이 끝나면 다시 정리하는 중이 아니다`() {
        val itemId = failedWithCategory()
        service.retry(memberId, itemId)
        val job = jobs.all().single()
        jobs.failUnfinished(job.id!!, "LINK_TIMEOUT", null, NOW)

        assertEquals(ItemRetryState.AVAILABLE, service.detail(memberId, itemId).retry)
    }

    @Test
    fun `카테고리가 없는 정리 실패 저장물은 상세에서 다시 정리하는 중으로 보지 않는다`() {
        val itemId = items.put(
            savedItem(
                memberId = memberId,
                processStatus = ProcessStatus.FAILED,
                failCode = ItemFailReason.TEMPORARY,
                category = null,
            ),
        ).id!!
        jobs.create(ProcessingJob.create(itemId, JobType.EMBED, JobReason.RETRY, NOW))

        assertEquals(ItemRetryState.AVAILABLE, service.detail(memberId, itemId).retry)
    }

    @Test
    fun `다시 정리의 벡터 단계에서 메모를 고치면 메모는 저장하고 메모 자동 분류는 만들지 않는다`() {
        // 메모 자동 분류가 가장 최근 정리 작업이 되면 메모 벡터 작업이 다시 정리를 마무리하지 못해 정리 실패에 남는다.
        val itemId = failedWithCategory()
        val retry = jobs.create(ProcessingJob.create(itemId, JobType.ANALYZE, JobReason.RETRY, NOW))!!
        jobs.complete(retry.id!!, jobs.start(retry.id!!, NOW, NOW)!!, NOW)
        val embed = jobs.create(ProcessingJob.create(itemId, JobType.EMBED, JobReason.RETRY, NOW))!!
        jobs.start(embed.id!!, NOW, NOW)

        service.writeMemo(memberId, itemId, "주말에 갈 카페")

        assertEquals("주말에 갈 카페", items.findById(itemId)!!.memo)
        assertEquals(retry.id, jobs.findLatestAnalyze(itemId)!!.id)
    }

    @Test
    fun `메모 자동 분류를 만들기 전 가장 최근 정리 작업을 읽는 사이 다시 정리가 메모 벡터 작업으로 넘어가도 메모 자동 분류는 만들지 않는다`() {
        // 메모 자동 분류가 가장 최근 정리 작업이 되면 메모 벡터 작업이 다시 정리를 마무리하지 못해 정리 실패에 남는다.
        val itemId = failedWithCategory()
        val retry = jobs.create(ProcessingJob.create(itemId, JobType.ANALYZE, JobReason.RETRY, NOW))!!
        val attempt = jobs.start(retry.id!!, NOW, NOW)!!
        // 메모 저장은 가장 최근 정리 작업을 두 번 읽는다(진행 중인 메모 자동 분류 끝내기, 메모 자동 분류 만들기). 두 번째를 읽은 직후
        // 정리 작업이 끝나 메모 저장이 만든 메모 벡터 작업이 다시 정리를 이어받는다.
        var reads = 0
        jobs.afterFindLatestAnalyze = {
            if (++reads == 2) jobs.complete(retry.id!!, attempt, NOW)
        }

        service.writeMemo(memberId, itemId, "주말에 갈 카페")

        assertEquals(JobStatus.DONE, jobs.findById(retry.id!!)!!.status)
        assertEquals(retry.id, jobs.findLatestAnalyze(itemId)!!.id)
    }

    @Test
    fun `다시 정리의 벡터 작업 대신 대기 중인 메모 벡터 작업이 마무리할 때도 다시 정리하는 중이고 409 다`() {
        // 정리 단계에서 메모를 고쳐 메모 벡터 작업이 대기 중이면 다시 정리의 벡터 작업은 만들어지지 않는다(PRD 4-1 버튼 로딩).
        val itemId = failedWithCategory()
        retryAnalyzedWithPendingMemoEmbed(itemId)

        assertEquals(ItemRetryState.IN_PROGRESS, service.detail(memberId, itemId).retry)
        assertError(ItemError.ITEM_RETRY_NOT_ALLOWED) { service.retry(memberId, itemId) }
    }

    @Test
    fun `메모 벡터 작업이 마무리하는 다시 정리도 철회했다가 다시 동의하면 다시 정리하는 중이 아니다`() {
        val itemId = failedWithCategory()
        retryAnalyzedWithPendingMemoEmbed(itemId)
        withdraw()
        reagree()

        assertEquals(ItemRetryState.AVAILABLE, service.detail(memberId, itemId).retry)
    }

    @Test
    fun `메모 벡터 작업이 마무리하는 다시 정리 중에 메모를 다시 고쳐도 메모 자동 분류는 만들지 않는다`() {
        val itemId = failedWithCategory()
        val retry = retryAnalyzedWithPendingMemoEmbed(itemId)

        service.writeMemo(memberId, itemId, "다시 고친 메모")

        assertEquals(retry.id, jobs.findLatestAnalyze(itemId)!!.id)
    }

    @Test
    fun `상세가 가장 최근 정리 작업을 읽는 사이 다시 정리가 메모 벡터 작업으로 넘어가도 다시 정리하는 중이다`() {
        // 직접 고른 카테고리라 자동 분류 대상이 아니어서, 상세는 다시 정리 판정에서만 가장 최근 정리 작업을 읽는다.
        val itemId = failedWithCategory(source = CategorySource.USER)
        handOverToMemoEmbedRightAfterReadingLatestAnalyze(itemId)

        assertEquals(ItemRetryState.IN_PROGRESS, service.detail(memberId, itemId).retry)
    }

    @Test
    fun `AI 가 고른 카테고리여도 상세가 가장 최근 정리 작업을 읽는 사이 다시 정리가 넘어가면 다시 정리하는 중이다`() {
        // 자동 분류 대상이라 상세가 분류 중 판정을 위해 가장 최근 정리 작업을 먼저 읽는다.
        val itemId = failedWithCategory(source = CategorySource.AI)
        handOverToMemoEmbedRightAfterReadingLatestAnalyze(itemId)

        assertEquals(ItemRetryState.IN_PROGRESS, service.detail(memberId, itemId).retry)
    }

    @Test
    fun `다시 정리가 끝나 진행 중인 벡터 작업이 없으면 가장 최근 정리 작업이 다시 정리여도 다시 정리하는 중이 아니다`() {
        val itemId = failedWithCategory()
        val retry = jobs.create(ProcessingJob.create(itemId, JobType.ANALYZE, JobReason.RETRY, NOW))!!
        jobs.complete(retry.id!!, jobs.start(retry.id!!, NOW, NOW)!!, NOW)

        assertEquals(ItemRetryState.AVAILABLE, service.detail(memberId, itemId).retry)
    }

    /** 다시 정리의 정리 작업이 끝났고, 대기 중인 메모 벡터 작업 때문에 다시 정리의 벡터 작업이 만들어지지 않은 상태. */
    private fun retryAnalyzedWithPendingMemoEmbed(itemId: Long): ProcessingJob {
        val retry = jobs.create(ProcessingJob.create(itemId, JobType.ANALYZE, JobReason.RETRY, NOW))!!
        jobs.create(ProcessingJob.create(itemId, JobType.EMBED, JobReason.MEMO_CHANGED, NOW))!!
        jobs.complete(retry.id!!, jobs.start(retry.id!!, NOW, NOW)!!, NOW)
        check(jobs.create(ProcessingJob.create(itemId, JobType.EMBED, JobReason.RETRY, NOW)) == null)
        return retry
    }

    /**
     * 다시 정리의 정리 작업이 진행 중이고 메모 벡터 작업이 대기 중인 상태를 만든다. 가장 최근 정리 작업을 처음 읽은 직후에 정리 작업이
     * 끝나(DONE) 다시 정리가 대기 중인 메모 벡터 작업으로 넘어간다(`embedFinishesProcessing`). 처음부터 끝까지 다시 정리하는 중이다.
     */
    private fun handOverToMemoEmbedRightAfterReadingLatestAnalyze(itemId: Long) {
        val retry = jobs.create(ProcessingJob.create(itemId, JobType.ANALYZE, JobReason.RETRY, NOW))!!
        val attempt = jobs.start(retry.id!!, NOW, NOW)!!
        jobs.create(ProcessingJob.create(itemId, JobType.EMBED, JobReason.MEMO_CHANGED, NOW))!!
        jobs.afterFindLatestAnalyze = {
            jobs.afterFindLatestAnalyze = null
            jobs.complete(retry.id!!, attempt, NOW)
        }
    }

    private fun failedWithCategory(source: CategorySource = CategorySource.AI): Long = items.put(
        savedItem(
            memberId = memberId,
            processStatus = ProcessStatus.FAILED,
            failCode = ItemFailReason.TEMPORARY,
            category = Category.PLACE,
            categorySource = source,
        ),
    ).id!!

    /** 워커가 작업을 먼저 끝낸다. 철회한 다시 정리를 결과 없이 끝내는 것을 흉내 낸다. */
    private fun endByWorker(jobId: Long, now: Instant) {
        val attempt = jobs.start(jobId, now, now) ?: return
        jobs.fail(jobId, attempt, ItemJobError.RETRY_WITHDRAWN.name, null, now)
    }

    private fun withdraw() = appendAiTransfer(TermsAction.WITHDRAWN)

    private fun reagree() = appendAiTransfer(TermsAction.AGREED)

    private fun appendAiTransfer(action: TermsAction) {
        clock.advance(Duration.ofSeconds(1))
        members.appendTermsAgreements(
            memberId,
            listOf(
                TermsAgreement(TermsType.AI_TRANSFER, TermsType.AI_TRANSFER.currentVersion, action, clock.instant()),
            ),
            clock.instant(),
        )
    }

    private fun assertError(expected: Any, block: () -> Unit) {
        val error = assertFailsWith<AppException> { block() }
        assertEquals(expected, error.errorCode)
    }

    companion object {
        // 지금은 한국 시간 12/12 12:00 이다.
        private val NOW = Instant.parse("2026-12-12T03:00:00Z")
    }
}
