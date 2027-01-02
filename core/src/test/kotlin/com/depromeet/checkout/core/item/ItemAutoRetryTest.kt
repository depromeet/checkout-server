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
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * 한 번에 담은 것이 일시적 오류로 실패하면 30분 뒤에 한 번 더 정리한다(PRD IMPORT-03, spec `be/api-import.md` 7절
 * '자동으로 한 번 더 정리').
 */
class ItemAutoRetryTest {
    private val clock = FixedClock(NOW)
    private val items = FakeSavedItemRepository()
    private val members = FakeMemberRepository()
    private val jobs = FakeProcessingJobRepository { items.findById(it)?.memberId }
    private val queue = FakeJobQueue()
    private val service = itemService(items, members, jobs, queue, clock = clock)
    private val memberId = members.save(agreedMember()).id!!
    private val deadline = ProcessingDeadline(Duration.ofMinutes(5), Duration.ofHours(1))
    private val analyzeHandler = AnalyzeJobHandler(
        items,
        jobs,
        FakeLinkContentFetcher(),
        FakeItemAnalyzer(),
        MemberConsentService(members),
        FakeImageStorage(),
        clock,
    )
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

    @Test
    fun `일시적 오류로 실패하면 정리 실패 대신 정리 전으로 두고 30분 뒤에 할 작업을 만든다`() {
        val itemId = saveOne()

        val next = failAnalyze(itemId)

        assertEquals(emptyList(), next)
        assertEquals(ProcessStatus.PENDING, items.findById(itemId)!!.processStatus)
        val retry = jobs.findLatestAnalyze(itemId)!!
        assertEquals(JobReason.AUTO_RETRY to JobStatus.PENDING, retry.reason to retry.status)
        assertEquals(NOW.plus(Duration.ofMinutes(30)), retry.createdAt)
        assertTrue(queue.published.isEmpty())
    }

    @Test
    fun `자동으로 한 번 더 정리하는 동안 담기는 끝난 것으로 보고 실패나 확인이 필요한 정보로 세지 않는다`() {
        val itemId = saveOne()
        failAnalyze(itemId)

        val batch = assertNotNull(service.currentBatch(memberId))

        assertEquals(ImportBatchStatus.DONE, batch.status)
        assertEquals(
            listOf(1, 1, 0, 0),
            listOf(batch.totalCount, batch.finishedCount, batch.failedCount, batch.attentionCount),
        )
        assertEquals(0, service.limits(memberId).retry.used)
        assertEquals(
            listOf(ProcessStatus.PENDING),
            service.cardStatus(memberId, listOf(itemId)).items.map {
                it.processStatus
            },
        )
    }

    @Test
    fun `현황의 정리 중인 개수는 자동 정리를 기다리는 동안 세지 않고 시작하면 센다`() {
        val itemId = saveOne()
        assertEquals(1, service.summary(memberId).inProgressCount)

        failAnalyze(itemId)
        assertEquals(0, service.summary(memberId).inProgressCount)

        clock.advance(Duration.ofMinutes(30))
        assertEquals(0, service.summary(memberId).inProgressCount)
        start(itemId)
        assertEquals(1, service.summary(memberId).inProgressCount)
    }

    @Test
    fun `자동으로 정리하다 잠시 멈춰 다시 시도를 기다리는 것은 정리 중인 개수에 센다`() {
        val itemId = saveOne()
        failAnalyze(itemId)
        clock.advance(Duration.ofMinutes(30))
        val job = start(itemId)

        jobs.requeue(job.id!!, job.attemptCount, "LINK_UNAVAILABLE", null, clock.instant())

        assertEquals(1, service.summary(memberId).inProgressCount)
    }

    @Test
    fun `한 번 더 정리한 것이 또 실패하면 정리 실패이고 다시 만들지 않는다`() {
        val itemId = saveOne()
        failAnalyze(itemId)
        clock.advance(Duration.ofMinutes(30))

        failAnalyze(itemId)

        val item = items.findById(itemId)!!
        assertEquals(ProcessStatus.FAILED to ItemFailReason.TEMPORARY, item.processStatus to item.failCode)
        assertTrue(jobs.findActive(itemId).isEmpty())
        assertEquals(1, service.currentBatch(memberId)?.failedCount)
    }

    @Test
    fun `벡터를 만들다 일시적 오류로 실패해도 한 번 더 정리한다`() {
        val itemId = saveOne()
        val embed = startedEmbed(itemId)

        failEmbed(embed)

        assertEquals(ProcessStatus.PENDING, items.findById(itemId)!!.processStatus)
        assertEquals(JobReason.AUTO_RETRY, jobs.findLatestAnalyze(itemId)!!.reason)
    }

    @Test
    fun `한 번 더 정리한 것의 벡터를 만들다 실패하면 정리 실패다`() {
        val itemId = saveOne()
        failAnalyze(itemId)
        clock.advance(Duration.ofMinutes(30))

        failEmbed(startedEmbed(itemId))

        assertEquals(ProcessStatus.FAILED, items.findById(itemId)!!.processStatus)
    }

    @Test
    fun `시작하고 5분을 넘겨도 한 번 더 정리한다`() {
        val itemId = saveOne()
        start(itemId)
        clock.advance(Duration.ofMinutes(5))

        assertEquals(1, service.failOverdueProcessing())

        assertEquals(ProcessStatus.PENDING, items.findById(itemId)!!.processStatus)
        assertEquals(JobReason.AUTO_RETRY, jobs.findActive(itemId).single().reason)
    }

    @Test
    fun `요청하고 1시간 안에 시작하지 못해도 한 번 더 정리하고 그 1시간은 30분 뒤부터 새로 센다`() {
        val itemId = saveOne()
        clock.advance(Duration.ofHours(1))
        assertEquals(1, service.failOverdueProcessing())
        clock.advance(Duration.ofMinutes(89))
        assertEquals(0, service.failOverdueProcessing())

        clock.advance(Duration.ofMinutes(1))
        assertEquals(1, service.failOverdueProcessing())

        assertEquals(ProcessStatus.FAILED, items.findById(itemId)!!.processStatus)
        assertTrue(jobs.findActive(itemId).isEmpty())
    }

    @Test
    fun `하루 한도로 실패한 것과 하나씩 담은 것은 자동으로 다시 정리하지 않는다`() {
        val limited = saveOne()
        val single = service.save(memberId, "https://example.org/one", null).card.itemId

        failAnalyze(limited, code = LlmError.LLM_LIMIT_EXCEEDED.name)
        failAnalyze(single)

        listOf(limited, single).forEach {
            assertEquals(ProcessStatus.FAILED, items.findById(it)!!.processStatus)
            assertTrue(jobs.findActive(it).isEmpty())
        }
    }

    @Test
    fun `자동 정리에 실패한 뒤 사용자가 다시 정리해 실패해도 자동으로 다시 정리하지 않는다`() {
        val itemId = saveOne()
        failAnalyze(itemId, code = LlmError.LLM_LIMIT_EXCEEDED.name)
        clock.advance(Duration.ofDays(1))
        service.retry(memberId, itemId)

        failAnalyze(itemId)

        assertEquals(ProcessStatus.FAILED, items.findById(itemId)!!.processStatus)
        assertTrue(jobs.findActive(itemId).isEmpty())
    }

    @Test
    fun `마감 예약 작업이 먼저 한 번 더 정리하기로 했으면 뒤늦은 실패 처리가 정리 실패로 바꾸지 않는다`() {
        val itemId = saveOne()
        val job = start(itemId)
        jobs.fail(job.id!!, 1, "LINK_UNAVAILABLE", null, clock.instant())
        clock.advance(Duration.ofMinutes(5))
        service.failOverdueProcessing()

        analyzeHandler.onFailed(job, jobFailure("LINK_UNAVAILABLE", retryable = true))

        assertEquals(ProcessStatus.PENDING, items.findById(itemId)!!.processStatus)
        assertEquals(JobReason.AUTO_RETRY, jobs.findActive(itemId).single().reason)
    }

    @Test
    fun `정리 상태 카드의 요청 시각은 앞날로 바뀌지 않는다`() {
        val itemId = saveOne()
        failAnalyze(itemId)

        val card = service.importStatus(memberId, listOf(itemId)).items.single()

        assertEquals(NOW, card.requestedAt)
    }

    private fun saveOne(): Long {
        val request = ImportBatchRequest(
            UUID.randomUUID().toString(),
            ItemType.LINK,
            listOf("https://example.com/1"),
            imageIds = null,
            source = null,
        )
        service.saveBatch(memberId, request)
        return items.findPendingIds(memberId).single()
    }

    /** 가장 최근 정리 작업을 시작한다. */
    private fun start(itemId: Long): ProcessingJob {
        val job = jobs.findLatestAnalyze(itemId)!!
        jobs.start(job.id!!, clock.instant(), clock.instant())
        analyzeHandler.onStart(job)
        assertTrue(items.findById(itemId)!!.processStatus in setOf(ProcessStatus.PROCESSING, ProcessStatus.FAILED))
        return jobs.findById(job.id!!)!!
    }

    private fun failAnalyze(itemId: Long, code: String = "LINK_UNAVAILABLE"): List<Long> {
        val job = start(itemId)
        jobs.fail(job.id!!, job.attemptCount, code, null, clock.instant())
        return analyzeHandler.onFailed(job, jobFailure(code, retryable = true))
    }

    private fun startedEmbed(itemId: Long): ProcessingJob {
        val analyze = start(itemId)
        jobs.complete(analyze.id!!, analyze.attemptCount, clock.instant())
        val embed = jobs.create(analyze.followUp(JobType.EMBED, clock.instant()))!!
        jobs.start(embed.id!!, clock.instant(), clock.instant())
        return jobs.findById(embed.id!!)!!
    }

    private fun failEmbed(embed: ProcessingJob) {
        jobs.fail(embed.id!!, embed.attemptCount, "LLM_UNAVAILABLE", null, clock.instant())
        embedHandler.onFailed(embed, jobFailure("LLM_UNAVAILABLE", retryable = true))
    }

    companion object {
        private val NOW = Instant.parse("2027-01-01T03:00:00Z")
    }
}
