package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.image.FakeImageStorage
import com.depromeet.checkout.core.item.processing.AnalyzeJobHandler
import com.depromeet.checkout.core.item.processing.EmbedJobHandler
import com.depromeet.checkout.core.item.processing.FakeItemAnalyzer
import com.depromeet.checkout.core.job.FakeJobQueue
import com.depromeet.checkout.core.job.FakeProcessingJobRepository
import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobStatus
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.job.jobFailure
import com.depromeet.checkout.core.link.FakeLinkContentFetcher
import com.depromeet.checkout.core.llm.FakeEmbeddingClient
import com.depromeet.checkout.core.llm.FakeLlmClient
import com.depromeet.checkout.core.llm.FakeLlmUsageRepository
import com.depromeet.checkout.core.llm.LlmError
import com.depromeet.checkout.core.llm.LlmService
import com.depromeet.checkout.core.llm.llmUsageSettings
import com.depromeet.checkout.core.member.FakeMemberRepository
import com.depromeet.checkout.core.member.MemberAccountService
import com.depromeet.checkout.core.member.MemberConsentService
import com.depromeet.checkout.core.member.agreedMember
import com.depromeet.checkout.core.member.aiTransferWithdrawnMember
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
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
@ExtendWith(OutputCaptureExtension::class)
class ItemProcessingDeadlineTest {
    private val clock = FixedClock(NOW)
    private val items = FakeSavedItemRepository()
    private val members = FakeMemberRepository()
    private val jobs = FakeProcessingJobRepository { items.findById(it)?.memberId }
    private val queue = FakeJobQueue()
    private val service = itemService(items, members, jobs, queue, clock = clock)
    private val memberId = members.save(agreedMember()).id!!
    private val deadline = ProcessingDeadline(LIMIT, START_LIMIT)
    private val embedHandler = EmbedJobHandler(
        items,
        jobs,
        LlmService(
            FakeLlmClient(),
            FakeEmbeddingClient(vectorOf = { floatArrayOf(0.6f, 0.8f) }),
            FakeLlmUsageRepository(),
            MemberAccountService(FakeMemberRepository()),
            llmUsageSettings(memberDailyTokenLimit = 1_000_000, globalDailyTokenLimit = 10_000_000),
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
        FakeImageStorage(),
        clock,
    )

    @Test
    fun `처음 정리를 요청하고 5분이 지나도 정리 중이면 남은 작업을 끝내고 정리 실패가 된다`() {
        val itemId = item(ProcessStatus.PROCESSING)
        val analyze = started(itemId, JobType.ANALYZE, JobReason.INITIAL)
        clock.advance(LIMIT)

        val ended = service.failOverdueProcessing()

        assertEquals(1, ended)
        assertFailedTemporary(itemId)
        val item = items.findById(itemId)!!
        assertEquals(Category.ETC to CategorySource.AI, item.category to item.categorySource)
        val job = jobs.findById(analyze.id!!)!!
        assertEquals(JobStatus.FAILED, job.status)
        assertEquals(ItemJobError.PROCESSING_TIME_LIMIT.name, job.lastErrorCode)
        // 메모가 없어 메모 자동 분류를 만들지 않는다.
        assertTrue(jobs.findActive(itemId).isEmpty())
        assertTrue(queue.published.isEmpty())
    }

    @Test
    fun `메모가 있고 카테고리가 없는 저장물이 마감으로 정리 실패가 되면 메모 자동 분류와 메모 벡터 작업을 만들어 발행한다`() {
        val itemId = item(ProcessStatus.PROCESSING, memo = "나트랑 숙소")
        started(itemId, JobType.ANALYZE, JobReason.INITIAL)
        clock.advance(LIMIT)

        service.failOverdueProcessing()

        assertFailedTemporary(itemId)
        val next = jobs.findActive(itemId)
        assertEquals(
            setOf(JobType.ANALYZE to JobReason.MEMO_CLASSIFY, JobType.EMBED to JobReason.MEMO_CHANGED),
            next.map { it.jobType to it.reason }.toSet(),
        )
        assertEquals(next.map { it.id!! }.toSet(), queue.published.toSet())
    }

    @Test
    fun `AI 가 고른 기타인 정리 실패 저장물의 다시 정리가 마감으로 끝나도 메모 자동 분류를 시작한다`() {
        val itemId = failedWithCategory(ItemFailReason.TEMPORARY, Category.ETC, memo = "나트랑 숙소")
        retryStarted(itemId)
        clock.advance(LIMIT)

        service.failOverdueProcessing()

        assertFailedTemporary(itemId)
        assertEquals(JobReason.MEMO_CLASSIFY, jobs.findLatestAnalyze(itemId)!!.reason)
    }

    @Test
    fun `메모가 있어도 기타가 아닌 카테고리가 있으면 다시 정리가 마감으로 끝날 때 메모 자동 분류를 만들지 않는다`() {
        val itemId = failedWithCategory(ItemFailReason.TEMPORARY, Category.PLACE, memo = "나트랑 숙소")
        retryStarted(itemId)
        clock.advance(LIMIT)

        service.failOverdueProcessing()

        assertEquals(JobReason.RETRY, jobs.findLatestAnalyze(itemId)!!.reason)
        assertTrue(jobs.findActive(itemId).isEmpty())
    }

    @Test
    fun `마감으로 끝낸 로그는 경보 job-failed 가 찾는 문구와 형식을 지킨다`(output: CapturedOutput) {
        val itemId = item(ProcessStatus.PROCESSING)
        val analyze = job(itemId, JobType.ANALYZE, JobReason.INITIAL)
        jobs.start(analyze.id!!, clock.instant(), clock.instant())
        clock.advance(LIMIT)

        service.failOverdueProcessing()

        // 경보 job-failed(user-features.yaml)가 이 문구를 센다.
        val line = output.out.lines().single { "정리 5분 마감으로 끝낸다" in it }
        assertTrue(" WARN " in line, line)
        assertTrue(line.endsWith("정리 5분 마감으로 끝낸다: savedItemId=$itemId, platform=BLOG, stage=ANALYZING"), line)
    }

    @Test
    fun `차례를 기다린 시간은 5분에 넣지 않는다`() {
        val itemId = item(ProcessStatus.PENDING)
        val analyze = job(itemId, JobType.ANALYZE, JobReason.INITIAL)
        clock.advance(Duration.ofMinutes(59))
        assertEquals(0, service.failOverdueProcessing())
        jobs.start(analyze.id!!, clock.instant(), clock.instant())
        items.startProcessing(itemId, clock.instant())

        clock.advance(LIMIT.minusSeconds(1))
        assertEquals(0, service.failOverdueProcessing())
        clock.advance(Duration.ofSeconds(1))
        assertEquals(1, service.failOverdueProcessing())

        assertFailedTemporary(itemId)
    }

    @Test
    fun `다시 시도해도 5분은 처음 시작한 때부터 센다`() {
        val itemId = item(ProcessStatus.PROCESSING)
        val analyze = started(itemId, JobType.ANALYZE, JobReason.INITIAL)
        clock.advance(Duration.ofMinutes(4))
        jobs.requeue(analyze.id!!, 1, "LLM_UNAVAILABLE", null, clock.instant())
        jobs.start(analyze.id, clock.instant(), clock.instant())
        clock.advance(Duration.ofMinutes(1))

        service.failOverdueProcessing()

        assertFailedTemporary(itemId)
    }

    @Test
    fun `차례를 기다리던 정리 전 저장물은 1시간이 지나도 시작하지 못하면 정리 실패가 된다`() {
        val itemId = item(ProcessStatus.PENDING)
        job(itemId, JobType.ANALYZE, JobReason.INITIAL)
        clock.advance(START_LIMIT)

        service.failOverdueProcessing()

        assertFailedTemporary(itemId)
    }

    @Test
    fun `벡터 단계도 5분에 들어 처음 정리를 요청하고 5분이 지나면 벡터 작업을 끝낸다`() {
        val itemId = item(ProcessStatus.PROCESSING)
        done(job(itemId, JobType.ANALYZE, JobReason.INITIAL))
        clock.advance(Duration.ofMinutes(4))
        val embed = followUpEmbed(itemId)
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
        started(itemId, JobType.ANALYZE, JobReason.INITIAL)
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
        started(itemId, JobType.ANALYZE, JobReason.INITIAL)
        clock.advance(Duration.ofHours(1))

        service.failOverdueProcessing()

        assertEquals(ProcessStatus.PROCESSING, items.findById(itemId)!!.processStatus)
    }

    @Test
    fun `마감으로 정리 실패가 된 저장물의 다시 정리는 바로 받고 기타로 컬렉션에 남긴다`() {
        val itemId = item(ProcessStatus.PROCESSING)
        started(itemId, JobType.ANALYZE, JobReason.INITIAL)
        clock.advance(LIMIT)
        service.failOverdueProcessing()

        service.retry(memberId, itemId)

        val item = items.findById(itemId)!!
        assertEquals(ProcessStatus.FAILED to Category.ETC, item.processStatus to item.category)
        assertEquals(JobReason.RETRY, jobs.findLatestAnalyze(itemId)!!.reason)
    }

    @Test
    fun `메모 벡터 작업은 끝내지 않는다`() {
        val itemId = item(ProcessStatus.PROCESSING)
        started(itemId, JobType.ANALYZE, JobReason.INITIAL)
        val memo = job(itemId, JobType.EMBED, JobReason.MEMO_CHANGED)
        clock.advance(LIMIT)

        service.failOverdueProcessing()

        assertFailedTemporary(itemId)
        assertEquals(JobStatus.PENDING, jobs.findById(memo.id!!)!!.status)
    }

    @Test
    fun `재분류 벡터 작업은 끝내지 않는다`() {
        val itemId = item(ProcessStatus.PROCESSING)
        started(itemId, JobType.ANALYZE, JobReason.INITIAL)
        val reclassified = job(itemId, JobType.EMBED, JobReason.CATEGORY_CHANGED)
        clock.advance(LIMIT)

        service.failOverdueProcessing()

        assertFailedTemporary(itemId)
        assertEquals(JobStatus.PENDING, jobs.findById(reclassified.id!!)!!.status)
    }

    @Test
    fun `다시 정리로 차례를 기다리던 정리 전 저장물도 1시간이 지나면 정리 실패가 된다`() {
        val itemId = item(ProcessStatus.PENDING)
        val retry = job(itemId, JobType.ANALYZE, JobReason.RETRY)
        clock.advance(START_LIMIT)

        service.failOverdueProcessing()

        assertFailedTemporary(itemId)
        assertEquals(JobStatus.FAILED, jobs.findById(retry.id!!)!!.status)
    }

    @Test
    fun `자동으로 한 번 더 하는 정리는 기다린 시간을 세지 않고 시작한 때부터 5분을 센다`() {
        val itemId = item(ProcessStatus.PENDING)
        fail(job(itemId, JobType.ANALYZE, JobReason.INITIAL))
        val at = clock.instant().plus(Duration.ofMinutes(30))
        val auto = jobs.create(ProcessingJob.create(itemId, JobType.ANALYZE, JobReason.AUTO_RETRY, at))!!

        clock.advance(Duration.ofMinutes(40))
        service.failOverdueProcessing()
        assertEquals(ProcessStatus.PENDING, items.findById(itemId)!!.processStatus)

        jobs.start(auto.id!!, clock.instant(), clock.instant())
        clock.advance(LIMIT.minusSeconds(1))
        service.failOverdueProcessing()
        assertEquals(ProcessStatus.PENDING, items.findById(itemId)!!.processStatus)

        clock.advance(Duration.ofSeconds(1))
        service.failOverdueProcessing()
        assertFailedTemporary(itemId)
        assertEquals(JobStatus.FAILED, jobs.findById(auto.id!!)!!.status)
    }

    @Test
    fun `카테고리가 있는 정리 실패 저장물의 다시 정리도 5분이 지나면 남은 작업을 끝내고 일시적 오류로 둔다`() {
        val itemId = failedWithCategory(ItemFailReason.DAILY_LIMIT)
        clock.advance(Duration.ofDays(1))
        retryStarted(itemId)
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
        val retryEmbed = followUpEmbed(itemId)

        runEmbed(retryEmbed)

        assertFailedTemporary(itemId)
    }

    @Test
    fun `다시 정리의 정리가 마감 직전에 끝나 벡터 작업이 늦게 생겨도 요청하고 5분이 지나면 일시적 오류가 된다`() {
        val itemId = failedWithCategory(ItemFailReason.DAILY_LIMIT)
        val retry = started(itemId, JobType.ANALYZE, JobReason.RETRY)
        clock.advance(LIMIT.minusSeconds(10))
        jobs.complete(retry.id!!, retry.attemptCount, clock.instant())
        val retryEmbed = followUpEmbed(itemId)
        clock.advance(Duration.ofSeconds(10))

        val ended = service.failOverdueProcessing()

        assertEquals(1, ended)
        assertFailedTemporary(itemId)
        assertEquals(ItemJobError.PROCESSING_TIME_LIMIT.name, jobs.findById(retryEmbed.id!!)!!.lastErrorCode)
    }

    @Test
    fun `다시 정리의 벡터를 만드는 동안 메모를 고쳐 메모 벡터 작업이 이어받아도 요청하고 5분이 지나면 일시적 오류가 된다`() {
        val itemId = failedWithSummary(ItemFailReason.DAILY_LIMIT)
        done(job(itemId, JobType.ANALYZE, JobReason.RETRY))
        val retryEmbed = followUpEmbed(itemId)
        val attempt = jobs.start(retryEmbed.id!!, clock.instant(), clock.instant())!!
        clock.advance(Duration.ofMinutes(2))
        job(itemId, JobType.EMBED, JobReason.MEMO_CHANGED)
        clock.advance(Duration.ofSeconds(1))
        jobs.complete(retryEmbed.id, attempt, clock.instant())
        clock.advance(LIMIT.minusSeconds(121))

        val ended = service.failOverdueProcessing()

        assertEquals(1, ended)
        assertFailedTemporary(itemId)
    }

    @Test
    fun `다시 정리의 벡터가 하루 한도로 실패한 뒤 메모를 고쳐도 예약 작업이 바로 실패 원인을 바꾸지 않는다`() {
        val itemId = failedWithSummary(ItemFailReason.DAILY_LIMIT)
        done(job(itemId, JobType.ANALYZE, JobReason.RETRY))
        fail(followUpEmbed(itemId))
        clock.advance(Duration.ofMinutes(6))
        job(itemId, JobType.EMBED, JobReason.MEMO_CHANGED)

        val ended = service.failOverdueProcessing()

        assertEquals(0, ended)
        assertEquals(ItemFailReason.DAILY_LIMIT, items.findById(itemId)!!.failCode)
    }

    @Test
    fun `예약 작업보다 먼저 끝난 다시 정리의 벡터 작업은 마감이 지났으면 일시적 오류로 끝낸다`() {
        val itemId = failedWithSummary(ItemFailReason.DAILY_LIMIT)
        val retry = started(itemId, JobType.ANALYZE, JobReason.RETRY)
        clock.advance(LIMIT.minusSeconds(10))
        jobs.complete(retry.id!!, retry.attemptCount, clock.instant())
        val retryEmbed = followUpEmbed(itemId)
        clock.advance(Duration.ofSeconds(10))

        runEmbed(retryEmbed)

        assertFailedTemporary(itemId)
    }

    @Test
    fun `마감이 지난 다시 정리의 벡터 작업이 하루 한도로 실패해도 일시적 오류로 끝낸다`() {
        val itemId = failedWithSummary(ItemFailReason.DAILY_LIMIT)
        done(job(itemId, JobType.ANALYZE, JobReason.RETRY))
        val retryEmbed = followUpEmbed(itemId)
        clock.advance(LIMIT)

        embedHandler.onFailed(retryEmbed, jobFailure(LlmError.LLM_LIMIT_EXCEEDED.name, retryable = false))

        assertFailedTemporary(itemId)
    }

    @Test
    fun `다시 정리의 벡터가 실패한 뒤 마감이 지나 메모를 고쳐 만든 벡터 작업은 정리 완료로 되살린다`() {
        val itemId = failedWithSummary(ItemFailReason.TEMPORARY)
        done(job(itemId, JobType.ANALYZE, JobReason.RETRY))
        fail(followUpEmbed(itemId))
        clock.advance(Duration.ofMinutes(6))
        val memoEmbed = job(itemId, JobType.EMBED, JobReason.MEMO_CHANGED)

        runEmbed(memoEmbed)

        assertEquals(ProcessStatus.DONE, items.findById(itemId)!!.processStatus)
    }

    @Test
    fun `실행 중이던 정리 작업은 마감으로 정리 실패가 된 저장물을 정리 중으로 되돌리지 않는다`() {
        val itemId = item(ProcessStatus.PENDING)
        val analyze = job(itemId, JobType.ANALYZE, JobReason.INITIAL)
        val attempt = jobs.start(analyze.id!!, clock.instant(), clock.instant())!!
        val running = jobs.findById(analyze.id)!!
        clock.advance(LIMIT)
        service.failOverdueProcessing()

        analyzeHandler.onStart(running)
        analyzeHandler.handle(running)

        assertFailedTemporary(itemId)
        assertEquals(0, jobs.complete(analyze.id, attempt, clock.instant()))
    }

    @Test
    fun `정리 실패로 바꿀 것이 없으면 다시 세지 않는다`() {
        val itemId = item(ProcessStatus.PROCESSING)
        started(itemId, JobType.ANALYZE, JobReason.INITIAL)
        clock.advance(LIMIT)
        service.failOverdueProcessing()

        val again = service.failOverdueProcessing()

        assertEquals(0, again)
    }

    @Test
    fun `지운 저장물은 그대로다`() {
        val itemId = item(ProcessStatus.PROCESSING)
        started(itemId, JobType.ANALYZE, JobReason.INITIAL)
        items.delete(itemId, clock.instant())
        clock.advance(LIMIT)

        service.failOverdueProcessing()

        assertNull(items.findById(itemId)!!.failCode)
    }

    private fun item(status: ProcessStatus, owner: Long = memberId, memo: String? = null): Long = items.put(
        savedItem(memberId = owner, processStatus = status, category = null, memo = memo, createdAt = clock.instant()),
    ).id!!

    private fun failedWithCategory(
        reason: ItemFailReason,
        category: Category = Category.PLACE,
        memo: String? = null,
    ): Long = items.put(
        savedItem(
            memberId = memberId,
            processStatus = ProcessStatus.FAILED,
            failCode = reason,
            category = category,
            memo = memo,
            createdAt = clock.instant(),
        ),
    ).id!!

    /** 벡터를 만들 요약이 있는, 카테고리가 있는 정리 실패 저장물. */
    private fun failedWithSummary(reason: ItemFailReason): Long = items.put(
        savedItem(
            memberId = memberId,
            processStatus = ProcessStatus.FAILED,
            failCode = reason,
            category = Category.PLACE,
            summary = "성수동 카페 소개",
            createdAt = clock.instant(),
        ),
    ).id!!

    private fun job(itemId: Long, type: JobType, reason: JobReason): ProcessingJob =
        jobs.create(ProcessingJob.create(itemId, type, reason, clock.instant()))!!

    /** 워커가 실행을 잡은 작업. 이때부터 5분을 센다. */
    private fun started(itemId: Long, type: JobType, reason: JobReason): ProcessingJob {
        val job = job(itemId, type, reason)
        jobs.start(job.id!!, clock.instant(), clock.instant())
        return jobs.findById(job.id)!!
    }

    /** 정리가 끝나며 이어서 만든 벡터 작업. */
    private fun followUpEmbed(itemId: Long): ProcessingJob =
        jobs.create(jobs.findLatestAnalyze(itemId)!!.followUp(JobType.EMBED, clock.instant()))!!

    /** 다시 정리를 받고 워커가 바로 실행을 잡는다. */
    private fun retryStarted(itemId: Long) {
        service.retry(memberId, itemId)
        jobs.start(jobs.findLatestAnalyze(itemId)!!.id!!, clock.instant(), clock.instant())
    }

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
        private val START_LIMIT = Duration.ofHours(1)
    }
}
