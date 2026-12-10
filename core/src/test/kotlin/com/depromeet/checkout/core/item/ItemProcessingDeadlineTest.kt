package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.job.FakeJobQueue
import com.depromeet.checkout.core.job.FakeProcessingJobRepository
import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobStatus
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.llm.FakeEmbeddingClient
import com.depromeet.checkout.core.llm.FakeLlmClient
import com.depromeet.checkout.core.llm.FakeLlmUsageRepository
import com.depromeet.checkout.core.llm.LlmService
import com.depromeet.checkout.core.llm.LlmUsageSettings
import com.depromeet.checkout.core.member.FakeMemberRepository
import com.depromeet.checkout.core.member.MemberConsentService
import com.depromeet.checkout.core.member.agreedMember
import com.depromeet.checkout.core.member.aiTransferWithdrawnMember
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 정리 5분 마감 예약 작업(spec `be/api-import.md` 2절 `failReason`, PRD IMPORT-03). 처음 정리 · 다시 정리를 요청하고 5분이 지나도
 * 정리 완료가 되지 않은 저장물을 정리 실패(일시적 오류)로 끝내고 남은 작업을 끝낸다.
 */
class ItemProcessingDeadlineTest {
    private val clock = FixedClock(NOW)
    private val items = FakeSavedItemRepository()
    private val members = FakeMemberRepository()
    private val jobs = FakeProcessingJobRepository { items.findById(it)?.memberId }
    private val queue = FakeJobQueue()
    private val service = itemService(items, members, jobs, queue, clock = clock)
    private val memberId = members.save(agreedMember()).id!!
    private val deadline = ProcessingDeadline(LIMIT)
    private val embedHandler = EmbedJobHandler(
        items,
        jobs,
        LlmService(
            FakeLlmClient(),
            FakeEmbeddingClient(vectorOf = { floatArrayOf(0.6f, 0.8f) }),
            FakeLlmUsageRepository(),
            LlmUsageSettings(memberDailyTokenLimit = 1_000_000, globalDailyTokenLimit = 10_000_000),
            clock,
        ),
        MemberConsentService(members),
        deadline,
        clock,
    )
    private val analyzeHandler = AnalyzeJobHandler(
        items,
        jobs,
        FakeLinkContentFetcher(),
        FakeItemAnalyzer(),
        MemberConsentService(members),
        clock,
    )

    @Test
    fun `처음 정리를 요청하고 5분이 지나도 정리 중이면 남은 작업을 끝내고 정리 실패가 된다`() {
        val itemId = item(ProcessStatus.PROCESSING)
        val analyze = job(itemId, JobType.ANALYZE, JobReason.INITIAL)
        clock.advance(LIMIT)

        val ended = service.failOverdueProcessing()

        assertEquals(1, ended)
        assertFailedTemporary(itemId)
        val job = jobs.findById(analyze.id!!)!!
        assertEquals(JobStatus.FAILED, job.status)
        assertEquals(AnalyzeJobHandler.ERROR_PROCESSING_TIME_LIMIT, job.lastErrorCode)
    }

    @Test
    fun `차례를 기다리던 정리 전 저장물도 5분이 지나면 정리 실패가 된다`() {
        val itemId = item(ProcessStatus.PENDING)
        job(itemId, JobType.ANALYZE, JobReason.INITIAL)
        clock.advance(LIMIT)

        service.failOverdueProcessing()

        assertFailedTemporary(itemId)
    }

    @Test
    fun `벡터 단계도 5분에 들어 처음 정리를 요청하고 5분이 지나면 벡터 작업을 끝낸다`() {
        val itemId = item(ProcessStatus.PROCESSING)
        done(job(itemId, JobType.ANALYZE, JobReason.INITIAL))
        clock.advance(Duration.ofMinutes(4))
        val embed = job(itemId, JobType.EMBED, JobReason.INITIAL)
        clock.advance(Duration.ofMinutes(1))

        service.failOverdueProcessing()

        assertFailedTemporary(itemId)
        assertEquals(JobStatus.FAILED, jobs.findById(embed.id!!)!!.status)
    }

    @Test
    fun `작업은 끝났는데 정리 중에 남은 저장물도 5분이 지나면 정리 실패가 된다`() {
        val itemId = item(ProcessStatus.PROCESSING)
        fail(job(itemId, JobType.ANALYZE, JobReason.INITIAL))
        clock.advance(LIMIT)

        service.failOverdueProcessing()

        assertFailedTemporary(itemId)
    }

    @Test
    fun `5분이 지나지 않은 저장물은 그대로다`() {
        val itemId = item(ProcessStatus.PROCESSING)
        job(itemId, JobType.ANALYZE, JobReason.INITIAL)
        clock.advance(LIMIT.minusSeconds(1))

        val ended = service.failOverdueProcessing()

        assertEquals(0, ended)
        assertEquals(ProcessStatus.PROCESSING, items.findById(itemId)!!.processStatus)
    }

    @Test
    fun `동의를 철회해 정리 전에 멈춘 저장물은 5분이 지나도 그대로다`() {
        val withdrawn = members.save(aiTransferWithdrawnMember()).id!!
        val itemId = item(ProcessStatus.PENDING, withdrawn)
        done(job(itemId, JobType.ANALYZE, JobReason.INITIAL))
        clock.advance(Duration.ofHours(1))

        service.failOverdueProcessing()

        assertEquals(ProcessStatus.PENDING, items.findById(itemId)!!.processStatus)
    }

    @Test
    fun `동의를 철회한 회원의 정리 중 저장물은 워커가 멈추기 전이라도 실패시키지 않는다`() {
        val withdrawn = members.save(aiTransferWithdrawnMember()).id!!
        val itemId = item(ProcessStatus.PROCESSING, withdrawn)
        job(itemId, JobType.ANALYZE, JobReason.INITIAL)
        clock.advance(Duration.ofHours(1))

        service.failOverdueProcessing()

        assertEquals(ProcessStatus.PROCESSING, items.findById(itemId)!!.processStatus)
    }

    @Test
    fun `마감으로 정리 실패가 된 저장물의 다시 정리는 바로 받는다`() {
        val itemId = item(ProcessStatus.PROCESSING)
        job(itemId, JobType.ANALYZE, JobReason.INITIAL)
        clock.advance(LIMIT)
        service.failOverdueProcessing()

        service.retry(memberId, itemId)

        assertEquals(ProcessStatus.PENDING, items.findById(itemId)!!.processStatus)
        assertEquals(JobReason.RETRY, jobs.findLatestAnalyze(itemId)!!.reason)
    }

    @Test
    fun `메모 벡터 작업은 끝내지 않는다`() {
        val itemId = item(ProcessStatus.PROCESSING)
        job(itemId, JobType.ANALYZE, JobReason.INITIAL)
        val memo = job(itemId, JobType.EMBED, JobReason.MEMO_CHANGED)
        clock.advance(LIMIT)

        service.failOverdueProcessing()

        assertFailedTemporary(itemId)
        assertEquals(JobStatus.PENDING, jobs.findById(memo.id!!)!!.status)
    }

    @Test
    fun `카테고리가 있는 정리 실패 저장물의 다시 정리도 5분이 지나면 남은 작업을 끝내고 일시적 오류로 둔다`() {
        val itemId = failedWithCategory(ItemFailReason.DAILY_LIMIT)
        clock.advance(Duration.ofDays(1))
        service.retry(memberId, itemId)
        clock.advance(LIMIT)

        service.failOverdueProcessing()

        val item = items.findById(itemId)!!
        assertEquals(ProcessStatus.FAILED, item.processStatus)
        assertEquals(ItemFailReason.TEMPORARY, item.failCode)
        assertEquals(Category.PLACE, item.category)
        assertTrue(jobs.findActiveRetry(listOf(itemId)).isEmpty())
        assertEquals(ItemRetryState.AVAILABLE, service.detail(memberId, itemId).retry)
    }

    @Test
    fun `다시 정리가 대기 중인 메모 벡터 작업에 넘어간 뒤에도 5분이 지나면 다시 정리하는 중이 아니다`() {
        val itemId = failedWithCategory(ItemFailReason.TEMPORARY)
        job(itemId, JobType.EMBED, JobReason.MEMO_CHANGED)
        done(job(itemId, JobType.ANALYZE, JobReason.RETRY))
        clock.advance(LIMIT)

        assertEquals(ItemRetryState.AVAILABLE, service.detail(memberId, itemId).retry)
    }

    @Test
    fun `마감으로 정리 실패가 된 다시 정리는 넘겨받은 메모 벡터 작업이 늦게 끝나도 정리 실패로 남는다`() {
        val itemId = items.put(
            savedItem(
                memberId = memberId,
                processStatus = ProcessStatus.FAILED,
                failCode = ItemFailReason.DAILY_LIMIT,
                category = Category.PLACE,
                summary = "성수동 카페 소개",
                memo = "주말에 가 볼 곳",
                createdAt = clock.instant(),
            ),
        ).id!!
        val memoEmbed = job(itemId, JobType.EMBED, JobReason.MEMO_CHANGED)
        done(job(itemId, JobType.ANALYZE, JobReason.RETRY))
        clock.advance(LIMIT)
        service.failOverdueProcessing()
        clock.advance(Duration.ofSeconds(20))

        runEmbed(memoEmbed)

        assertFailedTemporary(itemId)
        assertNotNull(items.findEmbedding(itemId))
    }

    @Test
    fun `마감이 지난 다시 정리의 벡터 작업은 정리 실패 저장물을 정리 완료로 바꾸지 않는다`() {
        val itemId = items.put(
            savedItem(
                memberId = memberId,
                processStatus = ProcessStatus.FAILED,
                failCode = ItemFailReason.TEMPORARY,
                category = Category.PLACE,
                summary = "성수동 카페 소개",
                createdAt = clock.instant(),
            ),
        ).id!!
        done(job(itemId, JobType.ANALYZE, JobReason.RETRY))
        clock.advance(LIMIT)
        val retryEmbed = job(itemId, JobType.EMBED, JobReason.RETRY)

        runEmbed(retryEmbed)

        assertFailedTemporary(itemId)
    }

    @Test
    fun `실행 중이던 정리 작업은 마감으로 정리 실패가 된 저장물을 정리 중으로 되돌리지 않는다`() {
        val itemId = item(ProcessStatus.PENDING)
        val analyze = job(itemId, JobType.ANALYZE, JobReason.INITIAL)
        clock.advance(LIMIT.minusSeconds(1))
        val attempt = jobs.start(analyze.id!!, clock.instant(), clock.instant())!!
        val running = jobs.findById(analyze.id)!!
        clock.advance(Duration.ofSeconds(1))
        service.failOverdueProcessing()

        analyzeHandler.onStart(running)
        analyzeHandler.handle(running)

        assertFailedTemporary(itemId)
        assertEquals(0, jobs.complete(analyze.id, attempt, clock.instant()))
    }

    @Test
    fun `정리 실패로 바꿀 것이 없으면 다시 세지 않는다`() {
        val itemId = item(ProcessStatus.PROCESSING)
        job(itemId, JobType.ANALYZE, JobReason.INITIAL)
        clock.advance(LIMIT)
        service.failOverdueProcessing()

        val again = service.failOverdueProcessing()

        assertEquals(0, again)
    }

    @Test
    fun `지운 저장물은 그대로다`() {
        val itemId = item(ProcessStatus.PROCESSING)
        job(itemId, JobType.ANALYZE, JobReason.INITIAL)
        items.delete(itemId, clock.instant())
        clock.advance(LIMIT)

        service.failOverdueProcessing()

        assertNull(items.findById(itemId)!!.failCode)
    }

    private fun item(status: ProcessStatus, owner: Long = memberId): Long = items.put(
        savedItem(memberId = owner, processStatus = status, category = null, createdAt = clock.instant()),
    ).id!!

    private fun failedWithCategory(reason: ItemFailReason): Long = items.put(
        savedItem(
            memberId = memberId,
            processStatus = ProcessStatus.FAILED,
            failCode = reason,
            category = Category.PLACE,
            createdAt = clock.instant(),
        ),
    ).id!!

    private fun job(itemId: Long, type: JobType, reason: JobReason): ProcessingJob =
        jobs.create(ProcessingJob.create(itemId, type, reason, clock.instant()))!!

    private fun done(job: ProcessingJob) {
        val attempt = jobs.start(job.id!!, clock.instant(), clock.instant())!!
        jobs.complete(job.id, attempt, clock.instant())
    }

    private fun fail(job: ProcessingJob) {
        val attempt = jobs.start(job.id!!, clock.instant(), clock.instant())!!
        jobs.fail(job.id, attempt, "LLM_UNAVAILABLE", null, clock.instant())
    }

    /** 워커처럼 실행을 잡고, 차례가 맞으면 결과를 저장한다. */
    private fun runEmbed(job: ProcessingJob) {
        val attempt = jobs.start(job.id!!, clock.instant(), clock.instant())!!
        val result = embedHandler.handle(jobs.findById(job.id)!!)
        if (jobs.complete(job.id, attempt, clock.instant()) == 1) result.save()
    }

    private fun assertFailedTemporary(itemId: Long) {
        val item = items.findById(itemId)!!
        assertEquals(ProcessStatus.FAILED, item.processStatus)
        assertEquals(ItemFailReason.TEMPORARY, item.failCode)
    }

    companion object {
        private val NOW = Instant.parse("2026-12-12T03:00:00Z")
        private val LIMIT = Duration.ofMinutes(5)
    }
}
