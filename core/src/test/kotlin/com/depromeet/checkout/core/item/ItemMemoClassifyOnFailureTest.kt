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
        llmUsageSettings(memberDailyTokenLimit = 1_000_000, globalDailyTokenLimit = 10_000_000),
        clock,
    )
    private val worker = ProcessingJobService(
        jobs,
        queue,
        listOf(
            AnalyzeJobHandler(items, jobs, fetcher, analyzer, consent, FakeImageStorage(), clock),
            EmbedJobHandler(
                items,
                jobs,
                llmService,
                consent,
                ProcessingDeadline(Duration.ofMinutes(5), Duration.ofHours(1)),
                clock,
            ),
        ),
        JobCompletionService(jobs, clock),
        ProcessingJobSettings(
            maxAttempts = 3,
            runningTimeout = Duration.ofMinutes(5),
            republishAfter = Duration.ofMinutes(10),
            republishBatchSize = 100,
            retryDelay = Duration.ofSeconds(30),
            waitingInFlight = 6,
        ),
        clock,
    )
    private val service = itemService(items, members, jobs, queue, clock = clock)
    private val memberId = members.save(agreedMember()).id!!

    @Test
    fun `메모가 있는 저장물이 정리에 실패하면 기타로 컬렉션에 들어가고 상세는 정리 실패이면서 분류 중이다`() {
        val itemId = failedInitial(memo = "나트랑 숙소")

        val detail = service.detail(memberId, itemId)

        assertEquals(
            listOf(itemId),
            service.list(memberId, ItemFilter.ALL, cursor = null, size = 10).items.map {
                it.itemId
            },
        )
        assertEquals(Category.ETC, detail.category)
        assertEquals(ProcessStatus.FAILED, detail.processStatus)
        assertEquals(ItemReclassifyState.IN_PROGRESS, detail.reclassify)
    }

    @Test
    fun `메모 없이 정리에 실패한 저장물은 컬렉션 개수와 목록에 들어가고 정리 상태 목록에서는 빠진다`() {
        val itemId = failedInitial(memo = null)

        assertEquals(1, service.summary(memberId).totalCount)
        assertEquals(
            listOf(itemId),
            service.list(memberId, ItemFilter.ALL, cursor = null, size = 10).items.map {
                it.itemId
            },
        )
        assertTrue(service.importList(memberId, ImportFilter.ALL, cursor = null, size = 10).items.isEmpty())
    }

    @Test
    fun `정리 실패로 기타가 된 저장물을 상세에서 다시 정리해 성공하면 정리 완료와 새 카테고리가 된다`() {
        val itemId = failedInitial(memo = null, error = LinkError.LINK_UNAVAILABLE, attempts = 3)
        val failed = service.detail(memberId, itemId)
        fetcher.failWith = null

        service.retry(memberId, itemId)
        processAll()

        assertEquals(ItemFailReason.TEMPORARY to ItemRetryState.AVAILABLE, failed.failReason to failed.retry)
        val item = items.findById(itemId)!!
        assertEquals(ProcessStatus.DONE, item.processStatus)
        assertEquals(Category.PLACE to CategorySource.AI, item.category to item.categorySource)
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

    @Test
    fun `내용 정리는 기타로 끝나고 벡터만 끝내 실패해도 메모로 분류하고 벡터를 저장한다`() {
        val itemId = pendingInitial(memo = "나트랑 숙소")
        analyzer.analysis = analyzer.analysis.copy(category = Category.ETC)
        worker.process(queue.receive(1).single())

        failEmbedding()
        analyzer.analysis = analyzer.analysis.copy(category = Category.PLACE)
        processAll()

        val item = items.findById(itemId)!!
        assertEquals(ProcessStatus.FAILED, item.processStatus)
        assertEquals(Category.PLACE to CategorySource.AI, item.category to item.categorySource)
        assertNotNull(items.findEmbedding(itemId))
    }

    @Test
    fun `다시 정리의 벡터 단계에서 쓴 메모도 벡터가 끝내 실패하면 그 메모로 분류한다`() {
        val itemId = failedInitial(memo = null, error = LinkError.LINK_UNAVAILABLE, attempts = 3)
        fetcher.failWith = null
        analyzer.analysis = analyzer.analysis.copy(category = Category.ETC)
        service.retry(memberId, itemId)
        worker.process(queue.receive(1).single())
        service.writeMemo(memberId, itemId, "나트랑 숙소")

        failEmbedding()
        analyzer.analysis = analyzer.analysis.copy(category = Category.PLACE)
        processAll()

        assertEquals("나트랑 숙소", analyzer.requests.last().memo)
        assertEquals(Category.PLACE, items.findById(itemId)!!.category)
    }

    @Test
    fun `접근할 수 없는 링크는 정리 완료이고 상세에 링크만 저장됐다고 나온다`() {
        val itemId = pendingInitial(memo = null)
        fetcher.failWith = AppException(LinkError.LINK_BLOCKED)

        processAll()

        val detail = service.detail(memberId, itemId)
        assertEquals(ProcessStatus.DONE to true, detail.processStatus to detail.linkOnly)
        assertNull(detail.failReason)
        assertEquals(ItemRetryState.HIDDEN, detail.retry)
        assertEquals(Category.ETC, detail.category)
    }

    /** 큐에 있는 벡터 작업을 세 번 실패시켜 끝낸 뒤 외부 장애를 푼다. */
    private fun failEmbedding() {
        embeddingClient.failWith = AppException(LlmError.LLM_UNAVAILABLE)
        val message = queue.receive(1).single()
        repeat(3) { worker.process(message) }
        embeddingClient.failWith = null
    }

    /** 저장물을 만들고, 처음 정리 작업을 발행해 워커가 [error] 로 실패시킨다. 다시 시도하는 오류면 [attempts] 번 받아 실패로 끝낸다. */
    private fun failedInitial(memo: String?, error: LinkError = LinkError.LINK_UNAVAILABLE, attempts: Int = 3): Long {
        val itemId = pendingInitial(memo)
        fetcher.failWith = AppException(error)
        val message = queue.receive(1).single()
        repeat(attempts) { worker.process(message) }
        return itemId
    }

    /** 저장물을 만들고 처음 정리 작업을 발행한다. */
    private fun pendingInitial(memo: String?): Long {
        val itemId = items.put(
            savedItem(
                memberId = memberId,
                processStatus = ProcessStatus.PENDING,
                category = null,
                title = null,
                ogImageUrl = null,
                memo = memo,
                memoWrittenAt = memo?.let { SAVED_AT },
                createdAt = SAVED_AT,
            ),
        ).id!!
        val job = jobs.create(ProcessingJob.create(itemId, JobType.ANALYZE, JobReason.INITIAL, clock.instant()))!!
        worker.publish(job.id!!)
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
