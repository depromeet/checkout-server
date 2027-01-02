package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.item.processing.EmbedJobHandler
import com.depromeet.checkout.core.job.FakeProcessingJobRepository
import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobStatus
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.link.CollectLevel
import com.depromeet.checkout.core.llm.FakeEmbeddingClient
import com.depromeet.checkout.core.llm.FakeLlmClient
import com.depromeet.checkout.core.llm.FakeLlmUsageRepository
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

/** 메모를 쓰고 지운 뒤 벡터 작업까지 끝났을 때의 검색 벡터와 채팅 검색(S-6 → EMBED → 검색). */
class ItemMemoEmbeddingTest {
    private val clock = FixedClock(NOW)
    private val members = FakeMemberRepository()
    private val items = FakeSavedItemRepository()
    private val jobs = FakeProcessingJobRepository()
    private val embeddingClient = FakeEmbeddingClient(vectorOf = { floatArrayOf(1f, 0f) })
    private val usages = FakeLlmUsageRepository()
    private val service = itemService(items, members, jobs, clock = clock)
    private val searchService =
        itemSearchService(items, members, embeddingClient = embeddingClient, usages = usages, clock = clock)
    private val handler = EmbedJobHandler(
        items,
        jobs,
        LlmService(
            FakeLlmClient(),
            embeddingClient,
            usages,
            MemberAccountService(FakeMemberRepository()),
            llmUsageSettings(memberDailyTokenLimit = 1_000_000, globalDailyTokenLimit = 10_000_000),
            clock,
        ),
        MemberConsentService(members),
        ProcessingDeadline(Duration.ofMinutes(5), Duration.ofHours(1)),
        clock,
    )
    private val memberId = members.save(agreedMember()).id!!

    @Test
    fun `메모만으로 벡터가 만들어진 저장물의 메모를 지우면 벡터가 없어지고 검색에 나오지 않는다`() {
        val id = memoOnlyItem("성수동 조용한 카페")
        assertEquals(listOf(id), search())

        service.writeMemo(memberId, id, null)
        runWaitingEmbedJobs()

        assertNull(items.findEmbedding(id))
        assertEquals(emptyList(), search())
    }

    @Test
    fun `벡터를 지워도 화면 상태는 그대로다`() {
        val id = memoOnlyItem("성수동 조용한 카페")

        service.writeMemo(memberId, id, null)
        runWaitingEmbedJobs()

        assertEquals(ProcessStatus.DONE, items.findById(id)!!.processStatus)
    }

    @Test
    fun `메모를 지워도 요약이 남는 저장물은 요약으로 벡터를 다시 만든다`() {
        val id = items.put(savedItem(memberId = memberId, summary = "카페 소개 글", memo = "주말에 갈 곳")).id!!
        runEmbed(id)
        val before = assertNotNull(items.findEmbedding(id))

        service.writeMemo(memberId, id, null)
        runWaitingEmbedJobs()

        val after = assertNotNull(items.findEmbedding(id))
        assertEquals(before.savedItemVersion + 1, after.savedItemVersion)
        assertEquals("카페 소개 글", embeddingClient.requests.last().text)
        assertEquals(listOf(id), search())
    }

    @Test
    fun `메모를 지웠다가 다시 쓰면 다시 쓴 메모의 벡터가 남는다`() {
        val id = memoOnlyItem("성수동 조용한 카페")

        service.writeMemo(memberId, id, null)
        service.writeMemo(memberId, id, "다시 쓴 메모")
        runWaitingEmbedJobs()

        val embedding = assertNotNull(items.findEmbedding(id))
        assertEquals(items.findById(id)!!.version, embedding.savedItemVersion)
        assertEquals(listOf(id), search())
    }

    @Test
    fun `메모가 지워진 저장물을 읽은 작업이 메모를 다시 쓴 뒤에 끝나면 다시 쓴 메모의 벡터가 남는다`() {
        val id = memoOnlyItem("성수동 조용한 카페")
        service.writeMemo(memberId, id, null)
        // 메모가 지워진 저장물을 읽은 작업이 결과를 저장하기 전에, 메모를 다시 쓰고 그 벡터가 먼저 저장된다.
        val late = handler.handle(start(waitingEmbedJobs().single()))
        service.writeMemo(memberId, id, "다시 쓴 메모")
        runWaitingEmbedJobs()

        late.save()

        val embedding = assertNotNull(items.findEmbedding(id))
        assertEquals(items.findById(id)!!.version, embedding.savedItemVersion)
    }

    @Test
    fun `예전 메모를 읽고 실행 중이던 벡터 작업이 메모를 지운 뒤에 끝나도 벡터를 되살리지 않는다`() {
        val id = memoOnlyItem("성수동 조용한 카페")
        service.writeMemo(memberId, id, "고친 메모")
        // 고친 메모로 벡터를 만든 작업이 결과를 저장하기 전에, 메모를 지우고 지우기 작업이 먼저 끝난다.
        val late = handler.handle(start(waitingEmbedJobs().single()))
        service.writeMemo(memberId, id, null)
        runWaitingEmbedJobs()
        assertNull(items.findEmbedding(id))

        late.save()

        assertNull(items.findEmbedding(id))
        assertEquals(emptyList(), search())
    }

    @Test
    fun `예전 메모로 벡터를 만든 작업이 메모를 지웠다가 다시 쓴 뒤에 끝나도 예전 메모의 벡터를 저장하지 않는다`() {
        val id = memoOnlyItem("성수동 조용한 카페")
        service.writeMemo(memberId, id, "고친 메모")
        // 고친 메모로 벡터를 만든 작업이 결과를 저장하기 전에, 메모를 지우고 지우기 작업이 끝난 뒤 메모를 다시 쓴다.
        val late = handler.handle(start(waitingEmbedJobs().single()))
        service.writeMemo(memberId, id, null)
        runWaitingEmbedJobs()
        service.writeMemo(memberId, id, "다시 쓴 메모")

        late.save()

        assertNull(items.findEmbedding(id))
        runWaitingEmbedJobs()
        assertEquals(items.findById(id)!!.version, assertNotNull(items.findEmbedding(id)).savedItemVersion)
        assertEquals("메모: 다시 쓴 메모", embeddingClient.requests.last().text)
    }

    /** 요약 없이 메모만 있는 정리 완료 저장물(링크만 저장)과 그 메모로 만든 벡터. */
    private fun memoOnlyItem(memo: String): Long {
        val id = items.put(
            savedItem(memberId = memberId, collectLevel = CollectLevel.LINK_MEMO, summary = null, memo = memo),
        ).id!!
        runEmbed(id)
        assertNotNull(items.findEmbedding(id))
        return id
    }

    private fun runEmbed(itemId: Long) {
        jobs.create(ProcessingJob.create(itemId, JobType.EMBED, JobReason.MEMO_CHANGED, clock.instant()))
        runWaitingEmbedJobs()
    }

    private fun waitingEmbedJobs(): List<ProcessingJob> =
        jobs.all().filter { it.jobType == JobType.EMBED && it.status in setOf(JobStatus.PENDING, JobStatus.QUEUED) }

    private fun runWaitingEmbedJobs() = waitingEmbedJobs().forEach { job ->
        val result = handler.handle(start(job))
        result.save()
    }

    /** 워커가 작업을 받아 실행 중으로 바꾼다. 실행 중인 벡터 작업이 있어도 새 벡터 작업을 만들 수 있다. */
    private fun start(job: ProcessingJob): ProcessingJob {
        jobs.start(job.id!!, clock.instant(), clock.instant())
        return jobs.findById(job.id)!!
    }

    private fun search(): List<Long> = searchService.searchRelated(memberId, "성수동 카페", 1, 5).map { it.item.id!! }

    companion object {
        private val NOW = Instant.parse("2026-12-09T03:00:00Z")
    }
}
