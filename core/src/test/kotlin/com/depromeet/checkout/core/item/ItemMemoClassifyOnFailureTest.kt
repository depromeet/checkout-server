package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.image.FakeImageStorage
import com.depromeet.checkout.core.item.processing.AnalyzeJobHandler
import com.depromeet.checkout.core.item.processing.EmbedJobHandler
import com.depromeet.checkout.core.item.processing.FakeItemAnalyzer
import com.depromeet.checkout.core.job.FakeJobQueue
import com.depromeet.checkout.core.job.FakeProcessingJobRepository
import com.depromeet.checkout.core.job.JobCompletionService
import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.job.ProcessingJobService
import com.depromeet.checkout.core.job.ProcessingJobSettings
import com.depromeet.checkout.core.link.FakeLinkContentFetcher
import com.depromeet.checkout.core.link.LinkError
import com.depromeet.checkout.core.llm.FakeEmbeddingClient
import com.depromeet.checkout.core.llm.FakeLlmClient
import com.depromeet.checkout.core.llm.FakeLlmUsageRepository
import com.depromeet.checkout.core.llm.LlmService
import com.depromeet.checkout.core.llm.LlmUsageSettings
import com.depromeet.checkout.core.member.FakeMemberRepository
import com.depromeet.checkout.core.member.MemberAccountService
import com.depromeet.checkout.core.member.MemberConsentService
import com.depromeet.checkout.core.member.agreedMember
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 메모가 있는 저장물이 정리에 실패하면 실패 직후 그 메모로 자동 분류하고 채팅 검색 데이터(벡터)도 만든다(PRD PROCESS-02 12/11).
 * 워커가 실패한 정리 작업을 처리한 뒤 이어서 발행된 작업까지 받아 처리하는 흐름을 끝까지 돌린다. 어떤 저장물에서 시작하는지는
 * `AnalyzeJobHandlerTest`, 발행은 [com.depromeet.checkout.core.job.ProcessingJobServiceTest] 가 본다.
 */
class ItemMemoClassifyOnFailureTest {
    private val clock = FixedClock(NOW)
    private val items = FakeSavedItemRepository()
    private val members = FakeMemberRepository()
    private val jobs = FakeProcessingJobRepository { items.findById(it)?.memberId }
    private val queue = FakeJobQueue()
    private val fetcher = FakeLinkContentFetcher()
    private val analyzer = FakeItemAnalyzer()
    private val embeddingClient = FakeEmbeddingClient(vectorOf = { floatArrayOf(0.6f, 0.8f) })
    private val consent = MemberConsentService(members)
    private val llmService = LlmService(
        FakeLlmClient(),
        embeddingClient,
        FakeLlmUsageRepository(),
        MemberAccountService(FakeMemberRepository()),
        LlmUsageSettings(memberDailyTokenLimit = 1_000_000, globalDailyTokenLimit = 10_000_000),
        clock,
    )
    private val worker = ProcessingJobService(
        jobs,
        queue,
        listOf(
            AnalyzeJobHandler(items, jobs, fetcher, analyzer, consent, FakeImageStorage(), clock),
            EmbedJobHandler(items, jobs, llmService, consent, ProcessingDeadline(Duration.ofMinutes(5)), clock),
        ),
        JobCompletionService(jobs, clock),
        ProcessingJobSettings(
            maxAttempts = 3,
            runningTimeout = Duration.ofMinutes(5),
            republishAfter = Duration.ofMinutes(10),
            republishBatchSize = 100,
            retryDelay = Duration.ofSeconds(30),
        ),
        clock,
    )
    private val service = itemService(items, members, jobs, queue, clock = clock)
    private val memberId = members.save(agreedMember()).id!!

    @Test
    fun `원문 접근 제한으로 정리에 실패하면 카드와 상세가 정리 실패이면서 분류 중이다`() {
        val itemId = failedInitial(memo = "나트랑 숙소")

        val card = service.importList(memberId, ImportFilter.ALL, cursor = null, size = 10).items.single()
        val detail = service.detail(memberId, itemId)

        assertEquals(ImportChip.FAILED, card.chip)
        assertTrue(card.reclassifying)
        assertEquals(ProcessStatus.FAILED, detail.processStatus)
        assertEquals(ItemReclassifyState.IN_PROGRESS, detail.reclassify)
    }

    @Test
    fun `정리 실패 직후 발행한 메모 자동 분류는 원문 없이 메모로만 분류해 정리 실패인 채 컬렉션에 넣는다`() {
        val itemId = failedInitial(memo = "나트랑 숙소")
        val fetchCount = fetcher.requests.size

        processAll()

        val request = analyzer.requests.single()
        assertEquals("나트랑 숙소", request.memo)
        assertNull(request.body)
        assertEquals(fetchCount, fetcher.requests.size)
        val item = items.findById(itemId)!!
        assertEquals(Category.PLACE, item.category)
        assertEquals(CategorySource.AI, item.categorySource)
        assertEquals(ProcessStatus.FAILED, item.processStatus)
        assertTrue(item.isInCollection())
    }

    @Test
    fun `정리 실패 직후 발행한 벡터 작업은 메모로 벡터를 저장한다`() {
        val itemId = failedInitial(memo = "나트랑 숙소")

        processAll()

        assertNotNull(items.findEmbedding(itemId))
        assertTrue(embeddingClient.requests.single().text.contains("메모: 나트랑 숙소"))
    }

    /** 메모가 있는 저장물을 만들고, 처음 정리 작업을 발행해 워커가 원문 접근 제한으로 실패시킨다. */
    private fun failedInitial(memo: String): Long {
        val itemId = items.put(
            savedItem(
                memberId = memberId,
                processStatus = ProcessStatus.PENDING,
                category = null,
                memo = memo,
                memoWrittenAt = SAVED_AT,
                createdAt = SAVED_AT,
            ),
        ).id!!
        fetcher.failWith = AppException(LinkError.LINK_NOT_FOUND)
        val job = jobs.create(ProcessingJob.create(itemId, JobType.ANALYZE, JobReason.INITIAL, clock.instant()))!!
        worker.publish(job.id!!)
        worker.process(queue.receive(1).single())
        return itemId
    }

    /** 큐에 남은 작업을 모두 처리한다. */
    private fun processAll() {
        generateSequence { queue.receive(1).singleOrNull() }.forEach { worker.process(it) }
    }

    companion object {
        private val NOW = Instant.parse("2026-12-12T03:00:00Z")
        private val SAVED_AT = Instant.parse("2026-12-01T00:00:00Z")
    }
}
