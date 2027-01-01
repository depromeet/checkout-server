package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.job.FakeJobQueue
import com.depromeet.checkout.core.job.FakeProcessingJobRepository
import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobStatus
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.member.FakeMemberRepository
import com.depromeet.checkout.core.member.MemberAccountService
import com.depromeet.checkout.core.member.MemberConsentService
import com.depromeet.checkout.core.member.agreedMember
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 정리 실패 저장물에 메모를 쓰거나 고치면(S-6) 메모로 카테고리를 고른다(ANALYZE `MEMO_CLASSIFY`, PRD PROCESS-02). */
class ItemMemoClassifyTest {
    private val clock = FixedClock(NOW)
    private val items = FakeSavedItemRepository()
    private val members = FakeMemberRepository()
    private val jobs = FakeProcessingJobRepository { items.findById(it)?.memberId }
    private val queue = FakeJobQueue()
    private val settings =
        ItemLimitSettings(linkWeekly = 20, retryDaily = 5, reclassifyDaily = 1, imageWeekly = 50, imageBatch = 20)
    private val service = itemService(items, members, jobs, queue, settings, clock = clock)
    private val writeService =
        ItemWriteService(
            members,
            MemberConsentService(members),
            items,
            FakeImportBatchRepository(),
            jobs,
            settings,
            ProcessingDeadline(Duration.ofMinutes(5), Duration.ofHours(1)),
            MemberAccountService(members),
        )
    private val memberId = members.save(agreedMember()).id!!

    @Test
    fun `정리 실패 저장물에 메모를 쓰면 메모 자동 분류 작업을 만들어 발행한다`() {
        val itemId = failed()

        service.writeMemo(memberId, itemId, "주말에 갈 카페")

        val job = jobs.all().single { it.jobType == JobType.ANALYZE }
        assertEquals(JobReason.MEMO_CLASSIFY, job.reason)
        assertEquals(JobStatus.QUEUED, job.status)
        assertTrue(job.id in queue.published)
    }

    @Test
    fun `메모 자동 분류는 하루 재분류 횟수에 세지 않는다`() {
        val itemId = failed()
        service.writeMemo(memberId, itemId, "주말에 갈 카페")
        val other = items.put(
            savedItem(
                memberId = memberId,
                category = null,
                memo = "메모",
                memoWrittenAt = SAVED_AT,
                createdAt = SAVED_AT,
            ),
        ).id!!

        val result = service.reclassify(memberId, other)

        assertEquals(1, result.limit.used)
    }

    @Test
    fun `메모를 지우거나 직접 고른 카테고리가 있으면 메모 자동 분류를 하지 않는다`() {
        val cleared = failed(memo = "메모")
        val chosen = failed(category = Category.PLACE, categorySource = CategorySource.USER)

        service.writeMemo(memberId, cleared, null)
        service.writeMemo(memberId, chosen, "메모")

        assertTrue(jobs.all().none { it.jobType == JobType.ANALYZE })
    }

    @Test
    fun `메모 자동 분류 중에 메모를 고치면 앞 작업을 끝내고 새 메모로 다시 분류한다`() {
        val itemId = failed()
        service.writeMemo(memberId, itemId, "처음 메모")
        val first = analyzeJobs(itemId).single()
        clock.advance(Duration.ofSeconds(30))

        service.writeMemo(memberId, itemId, "고친 메모")

        val (old, new) = analyzeJobs(itemId)
        assertEquals(first.id, old.id)
        assertEquals(JobStatus.FAILED, old.status)
        assertEquals(ItemJobError.MEMO_CLASSIFY_SUPERSEDED.name, old.lastErrorCode)
        assertEquals(JobReason.MEMO_CLASSIFY, new.reason)
        assertEquals(JobStatus.QUEUED, new.status)
    }

    @Test
    fun `메모 자동 분류를 끝낸 뒤 같은 메모를 먼저 저장한 요청에 밀려 메모를 바꾸지 못하면 메모 자동 분류를 다시 넣는다`() {
        val itemId = failed()
        service.writeMemo(memberId, itemId, "처음 메모")
        val first = analyzeJobs(itemId).single()
        // 앞 분류를 끝내는 사이 같은 메모로 고친 다른 요청이 먼저 저장한다. 그 요청의 메모 자동 분류는 아직 만들어지지 않았다.
        jobs.beforeFailUnfinished = { _, now -> items.updateMemo(itemId, "고친 메모", now) }

        val jobIds = writeService.changeMemo(itemId, "고친 메모", NOW)

        val (old, new) = analyzeJobs(itemId)
        assertEquals(first.id, old.id)
        assertEquals(ItemJobError.MEMO_CLASSIFY_SUPERSEDED.name, old.lastErrorCode)
        assertEquals(JobReason.MEMO_CLASSIFY, new.reason)
        assertEquals(listOf(new.id), jobIds)
    }

    @Test
    fun `처음 정리 작업이 아직 진행 중이면 메모만 저장하고 메모 자동 분류를 만들지 않는다`() {
        val itemId = failed()
        jobs.create(ProcessingJob.create(itemId, JobType.ANALYZE, JobReason.INITIAL, SAVED_AT))

        service.writeMemo(memberId, itemId, "메모")

        assertEquals("메모", items.findById(itemId)?.memo)
        assertEquals(listOf(JobReason.INITIAL), analyzeJobs(itemId).map { it.reason })
    }

    @Test
    fun `메모 자동 분류가 실행 중이어도 메모를 고치면 앞 작업을 끝내고 새 메모로 다시 분류한다`() {
        val itemId = failed()
        service.writeMemo(memberId, itemId, "처음 메모")
        val first = analyzeJobs(itemId).single()
        jobs.start(first.id!!, clock.instant(), clock.instant())

        service.writeMemo(memberId, itemId, "고친 메모")

        val (old, new) = analyzeJobs(itemId)
        assertEquals(JobStatus.FAILED, old.status)
        assertEquals(ItemJobError.MEMO_CLASSIFY_SUPERSEDED.name, old.lastErrorCode)
        assertEquals(JobReason.MEMO_CLASSIFY, new.reason)
    }

    @Test
    fun `처음 정리 작업이 실행 중이어도 메모만 저장하고 메모 자동 분류를 만들지 않는다`() {
        val itemId = failed()
        val job = jobs.create(ProcessingJob.create(itemId, JobType.ANALYZE, JobReason.INITIAL, SAVED_AT))!!
        jobs.start(job.id!!, SAVED_AT, SAVED_AT)

        service.writeMemo(memberId, itemId, "메모")

        assertEquals("메모", items.findById(itemId)?.memo)
        assertEquals(listOf(JobReason.INITIAL), analyzeJobs(itemId).map { it.reason })
        assertEquals(JobStatus.RUNNING, jobs.findById(job.id)!!.status)
    }

    @Test
    fun `메모 자동 분류 중이면 상세는 분류 중이고 정리 상태 카드는 정리 실패 칩에 분류 중이다`() {
        val itemId = failed()
        service.writeMemo(memberId, itemId, "메모")

        val detail = service.detail(memberId, itemId)
        val card = service.importList(memberId, ImportFilter.ALL, cursor = null, size = 10).items.single()

        assertEquals(ItemReclassifyState.IN_PROGRESS, detail.reclassify)
        assertEquals(ProcessStatus.FAILED, detail.processStatus)
        assertEquals(ImportChip.FAILED, card.chip)
        assertTrue(card.reclassifying)
    }

    @Test
    fun `메모 자동 분류가 못 찾고 끝나면 결과는 못 찾음이고 버튼은 보이지 않는다`() {
        val itemId = failed()
        service.writeMemo(memberId, itemId, "메모")
        finishLatestJob(itemId)

        val detail = service.detail(memberId, itemId)

        assertEquals(LastReclassifyResult.NOT_FOUND, detail.reclassifyResult)
        assertEquals(ItemReclassifyState.HIDDEN, detail.reclassify)
        assertNull(detail.category)
    }

    @Test
    fun `메모 자동 분류를 시작하고 5분이 지나면 분류 중 오류이고 카테고리를 기타로 보인다`() {
        val itemId = failed()
        service.writeMemo(memberId, itemId, "메모")
        startLatestJob(itemId)
        clock.advance(Duration.ofMinutes(5))

        val detail = service.detail(memberId, itemId)

        assertEquals(LastReclassifyResult.ERROR, detail.reclassifyResult)
        assertEquals(Category.ETC, detail.category)
    }

    @Test
    fun `차례를 기다리는 메모 자동 분류는 1시간이 되기 전까지 분류 중이고 1시간이 되면 분류 중 오류다`() {
        val itemId = failed()
        service.writeMemo(memberId, itemId, "메모")

        clock.advance(Duration.ofMinutes(59))
        assertEquals(ItemReclassifyState.IN_PROGRESS, service.detail(memberId, itemId).reclassify)
        clock.advance(Duration.ofMinutes(1))
        assertEquals(LastReclassifyResult.ERROR, service.detail(memberId, itemId).reclassifyResult)
    }

    @Test
    fun `AI 가 고른 카테고리가 있는 정리 실패 저장물도 메모를 고치면 다시 분류하고 상세는 분류 중이다`() {
        val itemId = failed(memo = "처음 메모", category = Category.PLACE)

        service.writeMemo(memberId, itemId, "고친 메모")

        assertEquals(listOf(JobReason.MEMO_CLASSIFY), analyzeJobs(itemId).map { it.reason })
        assertEquals(ItemReclassifyState.IN_PROGRESS, service.detail(memberId, itemId).reclassify)
    }

    @Test
    fun `AI 가 고른 카테고리가 있는 정리 실패 저장물의 메모 자동 분류가 5분을 넘기면 상세는 기타로 보인다`() {
        val itemId = failed(memo = "처음 메모", category = Category.PLACE)
        service.writeMemo(memberId, itemId, "고친 메모")
        startLatestJob(itemId)
        clock.advance(Duration.ofMinutes(5))

        val detail = service.detail(memberId, itemId)

        assertEquals(LastReclassifyResult.ERROR, detail.reclassifyResult)
        assertEquals(Category.ETC, detail.category)
    }

    @Test
    fun `메모 자동 분류 작업이 메모를 지워 실패로 끝났으면 결과는 못 찾음이다`() {
        val itemId = failed()
        service.writeMemo(memberId, itemId, "메모")
        service.writeMemo(memberId, itemId, null)
        jobs.failUnfinished(
            jobs.findLatestAnalyze(itemId)!!.id!!,
            ItemJobError.ITEM_VERSION_CONFLICT.name,
            null,
            clock.instant(),
        )

        val detail = service.detail(memberId, itemId)

        assertEquals(LastReclassifyResult.NOT_FOUND, detail.reclassifyResult)
        assertNull(detail.category)
    }

    @Test
    fun `메모 자동 분류 중에도 다시 정리를 받아들이고 메모 자동 분류는 끝낸다`() {
        val itemId = items.put(
            savedItem(
                memberId = memberId,
                processStatus = ProcessStatus.FAILED,
                failCode = ItemFailReason.TEMPORARY,
                category = null,
                createdAt = SAVED_AT,
            ),
        ).id!!
        service.writeMemo(memberId, itemId, "메모")

        service.retry(memberId, itemId)

        val (classify, retry) = analyzeJobs(itemId)
        assertEquals(JobStatus.FAILED, classify.status)
        assertEquals(ItemJobError.MEMO_CLASSIFY_SUPERSEDED.name, classify.lastErrorCode)
        assertEquals(JobReason.RETRY, retry.reason)
        assertEquals(ProcessStatus.PENDING, items.findById(itemId)!!.processStatus)
    }

    @Test
    fun `메모를 쓰고 바로 지운 메모 자동 분류는 분류 중으로 보이지 않고 결과는 못 찾음이다`() {
        val itemId = failed()
        service.writeMemo(memberId, itemId, "메모")
        service.writeMemo(memberId, itemId, null)

        val detail = service.detail(memberId, itemId)
        val card = service.importList(memberId, ImportFilter.ALL, cursor = null, size = 10).items.single()

        assertEquals(ItemReclassifyState.HIDDEN, detail.reclassify)
        assertEquals(LastReclassifyResult.NOT_FOUND, detail.reclassifyResult)
        assertFalse(card.reclassifying)
    }

    @Test
    fun `메모를 지운 메모 자동 분류가 5분 넘게 남아 있어도 기타가 아니라 미분류다`() {
        val itemId = failed()
        service.writeMemo(memberId, itemId, "메모")
        service.writeMemo(memberId, itemId, null)
        clock.advance(Duration.ofMinutes(6))

        val detail = service.detail(memberId, itemId)

        assertNull(detail.category)
        assertEquals(LastReclassifyResult.NOT_FOUND, detail.reclassifyResult)
    }

    @Test
    fun `AI 가 고른 카테고리가 있으면 분류 중 메모를 지워도 카테고리를 그대로 두고 결과가 없다`() {
        val itemId = failed(memo = "처음 메모", category = Category.PLACE)
        service.writeMemo(memberId, itemId, "고친 메모")
        service.writeMemo(memberId, itemId, null)
        clock.advance(Duration.ofMinutes(6))

        val detail = service.detail(memberId, itemId)

        assertEquals(Category.PLACE, detail.category)
        assertNull(detail.reclassifyResult)
    }

    @Test
    fun `AI 가 고른 카테고리가 있는데 메모를 지운 뒤 메모 자동 분류가 실패해도 오류로 보이지 않는다`() {
        val itemId = failed(memo = "처음 메모", category = Category.PLACE)
        service.writeMemo(memberId, itemId, "고친 메모")
        service.writeMemo(memberId, itemId, null)
        jobs.failUnfinished(
            jobs.findLatestAnalyze(itemId)!!.id!!,
            ItemJobError.ITEM_VERSION_CONFLICT.name,
            null,
            clock.instant(),
        )

        val detail = service.detail(memberId, itemId)

        assertEquals(Category.PLACE, detail.category)
        assertNull(detail.reclassifyResult)
    }

    @Test
    fun `AI 가 고른 기타가 있는데 메모를 지운 뒤 메모 자동 분류가 실패해도 기타를 그대로 두고 결과가 없다`() {
        val itemId = failed(memo = "처음 메모", category = Category.ETC)
        service.writeMemo(memberId, itemId, "고친 메모")
        service.writeMemo(memberId, itemId, null)
        jobs.failUnfinished(
            jobs.findLatestAnalyze(itemId)!!.id!!,
            ItemJobError.ITEM_VERSION_CONFLICT.name,
            null,
            clock.instant(),
        )

        val detail = service.detail(memberId, itemId)

        assertEquals(Category.ETC, detail.category)
        assertNull(detail.reclassifyResult)
    }

    @Test
    fun `새 메모로 대신해 끝낸 메모 자동 분류가 마지막 작업이어도 오류로 보이지 않는다`() {
        val itemId = failed(memo = "메모")
        val job = jobs.create(ProcessingJob.create(itemId, JobType.ANALYZE, JobReason.MEMO_CLASSIFY, clock.instant()))!!
        jobs.failUnfinished(job.id!!, ItemJobError.MEMO_CLASSIFY_SUPERSEDED.name, null, clock.instant())

        val detail = service.detail(memberId, itemId)

        assertNull(detail.category)
        assertNull(detail.reclassifyResult)
    }

    @Test
    fun `가장 최근 정리 작업은 생성 시각이 앞서도 나중에 만든 작업이다`() {
        val itemId = failed(memo = "메모")
        val later = jobs.create(
            ProcessingJob.create(itemId, JobType.ANALYZE, JobReason.MEMO_CLASSIFY, clock.instant()),
        )!!
        jobs.failUnfinished(later.id!!, ItemJobError.MEMO_CLASSIFY_SUPERSEDED.name, null, clock.instant())
        val created = jobs.create(
            ProcessingJob.create(itemId, JobType.ANALYZE, JobReason.MEMO_CLASSIFY, clock.instant().minusSeconds(1)),
        )!!

        assertEquals(created.id, jobs.findLatestAnalyze(itemId)!!.id)
    }

    // 다음 릴리스가 만든 MEMO_WRITTEN 작업이 남은 채 운영을 이 앱으로 되돌려도 같은 메모 자동 분류로 다룬다.

    @Test
    fun `다음 릴리스가 만든 메모 자동 분류 중에도 다시 정리를 받아들이고 그 분류는 끝낸다`() {
        val itemId = failed(memo = "메모", failCode = ItemFailReason.TEMPORARY)
        jobs.create(ProcessingJob.create(itemId, JobType.ANALYZE, JobReason.MEMO_WRITTEN, NOW))

        service.retry(memberId, itemId)

        val (classify, retry) = analyzeJobs(itemId)
        assertEquals(ItemJobError.MEMO_CLASSIFY_SUPERSEDED.name, classify.lastErrorCode)
        assertEquals(JobReason.RETRY, retry.reason)
    }

    @Test
    fun `다음 릴리스가 만든 메모 자동 분류 중에 메모를 고치면 그 분류를 끝내고 새 메모로 다시 분류한다`() {
        val itemId = failed(memo = "처음 메모")
        jobs.create(ProcessingJob.create(itemId, JobType.ANALYZE, JobReason.MEMO_WRITTEN, NOW))

        service.writeMemo(memberId, itemId, "고친 메모")

        val (old, new) = analyzeJobs(itemId)
        assertEquals(ItemJobError.MEMO_CLASSIFY_SUPERSEDED.name, old.lastErrorCode)
        assertEquals(JobReason.MEMO_CLASSIFY, new.reason)
    }

    @Test
    fun `다음 릴리스가 만든 메모 자동 분류도 기다린 시간은 세지 않고 시작하고 5분이 지나야 오류다`() {
        val itemId = failed(memo = "메모")
        jobs.create(ProcessingJob.create(itemId, JobType.ANALYZE, JobReason.MEMO_WRITTEN, NOW))
        clock.advance(Duration.ofMinutes(6))
        assertEquals(ItemReclassifyState.IN_PROGRESS, service.detail(memberId, itemId).reclassify)

        startLatestJob(itemId)
        clock.advance(Duration.ofMinutes(5))

        assertEquals(LastReclassifyResult.ERROR, service.detail(memberId, itemId).reclassifyResult)
    }

    @Test
    fun `다음 릴리스가 만든 메모 자동 분류도 메모를 지우면 분류 중으로 보이지 않는다`() {
        val itemId = failed(memo = "메모")
        jobs.create(ProcessingJob.create(itemId, JobType.ANALYZE, JobReason.MEMO_WRITTEN, NOW))
        assertEquals(ItemReclassifyState.IN_PROGRESS, service.detail(memberId, itemId).reclassify)

        service.writeMemo(memberId, itemId, null)

        assertEquals(ItemReclassifyState.HIDDEN, service.detail(memberId, itemId).reclassify)
    }

    @Test
    fun `다음 릴리스가 만든 메모 자동 분류 중에 메모를 지우면 그 분류가 끝난 뒤에도 결과는 못 찾음이다`() {
        val itemId = failed(memo = "메모")
        val job = jobs.create(ProcessingJob.create(itemId, JobType.ANALYZE, JobReason.MEMO_WRITTEN, NOW))!!
        service.writeMemo(memberId, itemId, null)
        assertEquals(LastReclassifyResult.NOT_FOUND, service.detail(memberId, itemId).reclassifyResult)

        jobs.failUnfinished(job.id!!, ItemJobError.MEMO_CLASSIFY_NO_RESULT.name, null, clock.instant())

        assertEquals(LastReclassifyResult.NOT_FOUND, service.detail(memberId, itemId).reclassifyResult)
    }

    @Test
    fun `다음 릴리스가 정리 완료 저장물에 만든 메모 자동 분류가 결과 없이 끝났으면 그 메모로 재분류할 수 있다`() {
        val itemId = items.put(
            savedItem(
                memberId = memberId,
                category = Category.ETC,
                categorySource = CategorySource.AI,
                memo = "메모",
                memoWrittenAt = NOW,
                createdAt = SAVED_AT,
            ),
        ).id!!
        val job = jobs.create(ProcessingJob.create(itemId, JobType.ANALYZE, JobReason.MEMO_WRITTEN, NOW))!!
        clock.advance(Duration.ofSeconds(10))
        jobs.failUnfinished(job.id!!, ItemJobError.MEMO_CLASSIFY_NO_RESULT.name, null, clock.instant())

        assertEquals(ItemReclassifyState.AVAILABLE, service.detail(memberId, itemId).reclassify)
        service.reclassify(memberId, itemId)

        assertEquals(JobReason.CATEGORY_CHANGED, jobs.findLatestAnalyze(itemId)!!.reason)
    }

    private fun failed(
        memo: String? = null,
        category: Category? = null,
        categorySource: CategorySource? = category?.let { CategorySource.AI },
        failCode: ItemFailReason = ItemFailReason.ACCESS_DENIED,
    ): Long = items.put(
        savedItem(
            memberId = memberId,
            processStatus = ProcessStatus.FAILED,
            failCode = failCode,
            category = category,
            categorySource = categorySource,
            memo = memo,
            memoWrittenAt = memo?.let { SAVED_AT },
            createdAt = SAVED_AT,
        ),
    ).id!!

    private fun analyzeJobs(itemId: Long): List<ProcessingJob> =
        jobs.all().filter { it.savedItemId == itemId && it.jobType == JobType.ANALYZE }.sortedBy { it.id }

    private fun startLatestJob(itemId: Long) {
        jobs.start(jobs.findLatestAnalyze(itemId)!!.id!!, clock.instant(), clock.instant())
    }

    private fun finishLatestJob(itemId: Long) {
        val jobId = jobs.findLatestAnalyze(itemId)!!.id!!
        val attempt = jobs.start(jobId, clock.instant(), clock.instant())!!
        jobs.complete(jobId, attempt, clock.instant())
    }

    companion object {
        private val NOW = Instant.parse("2026-12-12T03:00:00Z")
        private val SAVED_AT = Instant.parse("2026-12-01T00:00:00Z")
    }
}
