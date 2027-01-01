package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.item.processing.EmbedJobHandler
import com.depromeet.checkout.core.job.FakeJobQueue
import com.depromeet.checkout.core.job.FakeProcessingJobRepository
import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobStatus
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.job.processingJobService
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
import java.time.Duration
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 멈춘 저장물을 다시 챙기는 예약 작업. 정리 전에 멈춘 저장물의 처음 정리와, 벡터가 없거나 낡은 저장물의 벡터 작업을 다시 만든다. */
class ItemRecoveryTest {
    private val clock = FixedClock(Instant.parse("2026-12-09T03:00:00Z"))
    private val members = FakeMemberRepository()
    private val items = FakeSavedItemRepository()
    private val jobs = FakeProcessingJobRepository { items.findById(it)?.memberId }
    private val queue = FakeJobQueue()
    private val embeddingClient = FakeEmbeddingClient()
    private val service = itemService(items, members, jobs, queue, clock = clock)
    private val handler = EmbedJobHandler(
        items,
        jobs,
        LlmService(
            FakeLlmClient(),
            embeddingClient,
            FakeLlmUsageRepository(),
            MemberAccountService(members),
            llmUsageSettings(memberDailyTokenLimit = 1_000_000, globalDailyTokenLimit = 10_000_000),
            clock,
        ),
        MemberConsentService(members),
        ProcessingDeadline(Duration.ofMinutes(5), Duration.ofHours(1)),
        clock,
    )
    private val worker = processingJobService(jobs, queue, listOf(handler), clock)
    private val memberId = members.save(agreedMember()).id!!
    private val withdrawnMemberId = members.save(aiTransferWithdrawnMember()).id!!

    // 정리 전에 멈춘 저장물

    @Test
    fun `진행 중인 정리 작업이 없는 정리 전 저장물의 처음 정리 작업을 만들어 발행한다`() {
        val itemId = item(ProcessStatus.PENDING)

        assertEquals(1, service.resumeStalledItems())

        val job = jobs.all().single()
        assertEquals(
            Triple(itemId, JobType.ANALYZE, JobReason.INITIAL),
            Triple(job.savedItemId, job.jobType, job.reason),
        )
        assertEquals(listOf(job.id), queue.published)
    }

    @Test
    fun `정리 전 저장물을 이어 가는 예약 작업이 거듭 돌아도 진행 중인 작업이 있으면 더 만들지 않는다`() {
        item(ProcessStatus.PENDING)

        assertEquals(listOf(1, 0, 0), List(3) { service.resumeStalledItems() })
        assertEquals(1, jobs.all().size)
    }

    @Test
    fun `정리 전이 아니거나 지웠거나 외부 AI 로 보낼 수 없는 회원의 저장물은 이어 가지 않는다`() {
        listOf(ProcessStatus.PROCESSING, ProcessStatus.DONE, ProcessStatus.FAILED).forEach { item(it) }
        items.delete(item(ProcessStatus.PENDING), clock.instant())
        item(ProcessStatus.PENDING, owner = withdrawnMemberId)

        assertEquals(0, service.resumeStalledItems())
        assertTrue(jobs.all().isEmpty())
    }

    @Test
    fun `철회한 회원의 저장물이 앞을 가득 채워도 뒤에 있는 저장물을 이어 간다`() {
        repeat(150) { item(ProcessStatus.PENDING, owner = withdrawnMemberId) }
        val itemId = item(ProcessStatus.PENDING)

        assertEquals(1, service.resumeStalledItems())
        assertEquals(itemId, jobs.all().single().savedItemId)
    }

    @Test
    fun `한 저장물의 작업을 만들지 못해도 다음 저장물은 이어 간다`() {
        val broken = item(ProcessStatus.PENDING)
        val next = item(ProcessStatus.PENDING)
        jobs.createFailureFor = { if (it.savedItemId == broken) IllegalStateException("db") else null }

        assertEquals(1, service.resumeStalledItems())
        assertEquals(next, jobs.all().single().savedItemId)
    }

    @Test
    fun `한 번에 100개까지만 만들고 나머지는 다음에 만든다`() {
        repeat(101) { item(ProcessStatus.PENDING) }

        assertEquals(listOf(100, 1, 0), List(3) { service.resumeStalledItems() })
    }

    @Test
    fun `세 번 실패하면 남은 저장물은 그만하고 다음에 만든다`() {
        repeat(3) { item(ProcessStatus.PENDING) }
        item(ProcessStatus.PENDING)
        var calls = 0
        jobs.createFailureFor = { if (++calls <= 3) IllegalStateException("db") else null }

        assertEquals(0, service.resumeStalledItems())
        assertEquals(3, calls)
        assertEquals(4, service.resumeStalledItems())
    }

    // 벡터가 없거나 낡은 저장물

    @Test
    fun `벡터가 없는 정리 완료 저장물의 벡터를 다시 만든다`() {
        val itemId = item(ProcessStatus.DONE, memo = "카페")

        assertEquals(1, service.recreateEmbeddings())
        work()

        assertEquals(0, items.findEmbedding(itemId)!!.savedItemVersion)
        assertEquals(ProcessStatus.DONE, items.findById(itemId)!!.processStatus)
        assertEquals(0, service.recreateEmbeddings())
    }

    @Test
    fun `메모를 고친 뒤 벡터 작업이 끝내 실패한 저장물은 새 메모로 벡터를 다시 만든다`() {
        val itemId = item(ProcessStatus.DONE, memo = "예전 메모")
        service.recreateEmbeddings()
        work()
        embeddingClient.failWith = AppException(LlmError.LLM_UNAVAILABLE)
        clock.advance(Duration.ofMinutes(1))
        service.writeMemo(memberId, itemId, "새 메모")
        work()
        assertEquals(0, items.findEmbedding(itemId)!!.savedItemVersion)
        embeddingClient.failWith = null
        clock.advance(EmbeddingRecreation.RETRY_AFTER)

        assertEquals(1, service.recreateEmbeddings())
        work()

        assertEquals(1, items.findEmbedding(itemId)!!.savedItemVersion)
        assertEquals("메모: 새 메모", embeddingClient.requests.last().text)
    }

    @Test
    fun `벡터로 만들 내용이 없거나 정리 완료가 아니거나 지운 저장물은 벡터를 다시 만들지 않는다`() {
        item(ProcessStatus.DONE)
        item(ProcessStatus.DONE, memo = "\n\t")
        listOf(ProcessStatus.PENDING, ProcessStatus.PROCESSING, ProcessStatus.FAILED).forEach { item(it, memo = "카페") }
        items.delete(item(ProcessStatus.DONE, memo = "카페"), clock.instant())

        assertEquals(0, service.recreateEmbeddings())
        assertTrue(jobs.all().isEmpty())
    }

    @Test
    fun `외부 AI 로 보낼 수 없는 회원의 저장물은 벡터를 다시 만들지 않는다`() {
        item(ProcessStatus.DONE, owner = withdrawnMemberId, memo = "카페")

        assertEquals(0, service.recreateEmbeddings())
        assertTrue(jobs.all().isEmpty())
    }

    @Test
    fun `진행 중인 벡터 작업이나 정리 작업이 있으면 벡터 작업을 다시 만들지 않는다`() {
        val running = create(item(ProcessStatus.DONE, memo = "카페"), JobType.EMBED, JobReason.MEMO_CHANGED)
        jobs.start(running.id!!, clock.instant(), clock.instant())
        create(item(ProcessStatus.DONE, memo = "카페"), JobType.ANALYZE, JobReason.CATEGORY_CHANGED)

        assertEquals(0, service.recreateEmbeddings())
        assertEquals(2, jobs.all().size)
    }

    @Test
    fun `하루 한도 초과로 실패한 벡터는 다시 만들지 않는다`() {
        val itemId = item(ProcessStatus.DONE, memo = "카페")
        failed(create(itemId, JobType.EMBED, JobReason.MEMO_CHANGED), LlmError.LLM_LIMIT_EXCEEDED.name)

        assertEquals(0, service.recreateEmbeddings())
        clock.advance(Duration.ofDays(1))
        assertEquals(0, service.recreateEmbeddings())
    }

    @Test
    fun `계속 실패하는 저장물의 벡터 작업은 상한까지만 다시 만들고 메모를 고치면 다시 센다`() {
        val itemId = item(ProcessStatus.DONE)
        embeddingClient.failWith = AppException(LlmError.LLM_UNAVAILABLE)
        service.writeMemo(memberId, itemId, "카페")
        work()

        assertEquals(EmbeddingRecreation.LIMIT, recreateUntilStopped())

        clock.advance(Duration.ofMinutes(1))
        service.writeMemo(memberId, itemId, "식당")
        work()
        assertEquals(EmbeddingRecreation.LIMIT, recreateUntilStopped())
        assertNull(items.findEmbedding(itemId))
    }

    @Test
    fun `메모를 지운 뒤에도 다시 만드는 횟수를 새로 센다`() {
        val itemId = item(ProcessStatus.DONE, summary = "요약")
        service.writeMemo(memberId, itemId, "예전 메모")
        work()
        embeddingClient.failWith = AppException(LlmError.LLM_UNAVAILABLE)
        clock.advance(Duration.ofMinutes(1))
        service.writeMemo(memberId, itemId, "새 메모")
        work()
        assertEquals(EmbeddingRecreation.LIMIT, recreateUntilStopped())

        service.writeMemo(memberId, itemId, null)
        work()
        assertEquals(EmbeddingRecreation.LIMIT, recreateUntilStopped())
    }

    @Test
    fun `메모를 지워 내용이 없어졌는데 벡터를 지우지 못했으면 다시 지운다`() {
        val itemId = item(ProcessStatus.DONE)
        service.writeMemo(memberId, itemId, "지울 메모")
        work()
        clock.advance(Duration.ofMinutes(1))
        service.writeMemo(memberId, itemId, null)
        failed(jobs.all().last(), "JOB_UNEXPECTED_ERROR")
        assertNotNull(items.findEmbedding(itemId))
        clock.advance(EmbeddingRecreation.RETRY_AFTER)
        val calls = embeddingClient.requests.size

        assertEquals(1, service.recreateEmbeddings())
        work()

        assertNull(items.findEmbedding(itemId))
        assertEquals(calls, embeddingClient.requests.size)
        assertEquals(0, service.recreateEmbeddings())
    }

    @Test
    fun `마지막 실패 뒤 1시간이 지나야 벡터를 다시 만든다`() {
        val itemId = item(ProcessStatus.DONE)
        embeddingClient.failWith = AppException(LlmError.LLM_UNAVAILABLE)
        service.writeMemo(memberId, itemId, "카페")
        clock.advance(Duration.ofMinutes(30))
        work()

        clock.advance(EmbeddingRecreation.RETRY_AFTER.minusSeconds(1))
        assertEquals(0, service.recreateEmbeddings())
        clock.advance(Duration.ofSeconds(1))
        assertEquals(1, service.recreateEmbeddings())
    }

    @Test
    fun `카테고리만 바뀐 저장물은 벡터를 다시 만들지 않는다`() {
        val itemId = item(ProcessStatus.DONE)
        service.writeMemo(memberId, itemId, "예전 메모")
        work()
        clock.advance(Duration.ofMinutes(1))
        service.writeMemo(memberId, itemId, "카페")
        clock.advance(Duration.ofSeconds(5))
        work()
        clock.advance(Duration.ofMinutes(1))

        service.chooseCategory(memberId, itemId, Category.ETC)

        assertTrue(items.findEmbedding(itemId)!!.savedItemVersion < items.findById(itemId)!!.version)
        assertEquals(0, service.recreateEmbeddings())
    }

    @Test
    fun `벡터 작업이 철회로 벡터 없이 끝났으면 카테고리가 바뀌었어도 다시 만든다`() {
        val itemId = item(ProcessStatus.DONE)
        service.writeMemo(memberId, itemId, "예전 메모")
        work()
        clock.advance(Duration.ofMinutes(1))
        service.writeMemo(memberId, itemId, "카페")
        val skipped = jobs.all().last()
        jobs.complete(skipped.id!!, jobs.start(skipped.id!!, clock.instant(), clock.instant())!!, clock.instant())
        service.chooseCategory(memberId, itemId, Category.ETC)

        assertEquals(1, service.recreateEmbeddings())
    }

    @Test
    fun `벡터를 어느 작업이 만들었는지 알 수 없게 겹쳐 돌았으면 다시 만든다`() {
        val itemId = item(ProcessStatus.DONE)
        service.writeMemo(memberId, itemId, "예전 메모")
        val slow = jobs.all().last()
        val slowAttempt = jobs.start(slow.id!!, clock.instant(), clock.instant())!!
        clock.advance(Duration.ofSeconds(1))
        service.writeMemo(memberId, itemId, "카페")
        val last = jobs.all().last()
        clock.advance(Duration.ofSeconds(1))
        items.saveEmbedding(SavedItemEmbedding(itemId, memberId, floatArrayOf(1f), "model", 1, clock.instant()))
        jobs.complete(slow.id!!, slowAttempt, clock.instant())
        jobs.complete(last.id!!, jobs.start(last.id!!, clock.instant(), clock.instant())!!, clock.instant())

        assertEquals(1, service.recreateEmbeddings())
    }

    @Test
    fun `벡터를 다시 만들어도 정리 상태 카드의 요청 시각은 그대로다`() {
        val itemId = item(ProcessStatus.DONE, memo = "카페", category = null)
        val analyze = create(itemId, JobType.ANALYZE, JobReason.INITIAL)
        jobs.complete(analyze.id!!, jobs.start(analyze.id!!, clock.instant(), clock.instant())!!, clock.instant())
        failed(create(itemId, JobType.EMBED, JobReason.INITIAL), LlmError.LLM_UNAVAILABLE.name)
        val before = requestedAt()
        clock.advance(Duration.ofHours(1))

        assertEquals(1, service.recreateEmbeddings())

        assertEquals(analyze.createdAt, before)
        assertEquals(before, requestedAt())
    }

    private fun requestedAt(): Instant =
        service.importList(memberId, ImportFilter.ALL, cursor = null, size = 20).items.single().requestedAt

    @Test
    fun `벡터를 다시 만들 저장물은 행을 잠그고 정한다`() {
        val itemId = item(ProcessStatus.DONE, memo = "카페")

        service.recreateEmbeddings()

        assertEquals(listOf(itemId), items.lockedIds)
    }

    @Test
    fun `정리에 실패해 기타가 된 저장물은 이어 가지도 벡터를 다시 만들지도 않는다`() {
        val itemId = item(ProcessStatus.PROCESSING, memo = "카페", category = null, summary = "요약")
        items.failProcessing(itemId, ItemFailReason.TEMPORARY, clock.instant())
        clock.advance(Duration.ofHours(2))

        assertEquals(0, service.resumeStalledItems())
        assertEquals(0, service.recreateEmbeddings())

        assertEquals(Category.ETC, items.findById(itemId)!!.category)
        assertTrue(jobs.all().isEmpty())
    }

    @Test
    fun `자동으로 한 번 더 하는 정리나 메모를 써서 시작한 분류가 기다리고 있으면 작업을 더 만들지 않는다`() {
        val scheduledAt = clock.instant().plus(Duration.ofMinutes(30))
        val waiting = item(ProcessStatus.PENDING)
        jobs.create(ProcessingJob.create(waiting, JobType.ANALYZE, JobReason.AUTO_RETRY, scheduledAt))
        create(item(ProcessStatus.DONE, memo = "카페"), JobType.ANALYZE, JobReason.MEMO_WRITTEN)

        assertEquals(0, service.resumeStalledItems())
        assertEquals(0, service.recreateEmbeddings())

        assertEquals(2, jobs.all().size)
    }

    /** 예약 작업을 열 번 돌리고 그때마다 워커가 끝까지 처리한다. 다시 만든 작업 수를 돌려준다. */
    private fun recreateUntilStopped(): Int = (1..10).sumOf {
        clock.advance(Duration.ofHours(1))
        service.recreateEmbeddings().also { work() }
    }

    /** 받은 작업을 재시도까지 끝낸다. */
    private fun work() {
        repeat(3) {
            queue.receive(10).forEach(worker::process)
            queue.redeliver()
        }
    }

    private fun create(itemId: Long, type: JobType, reason: JobReason): ProcessingJob =
        jobs.create(ProcessingJob.create(itemId, type, reason, clock.instant()))!!

    private fun failed(job: ProcessingJob, code: String) {
        val attempt = jobs.start(job.id!!, clock.instant(), clock.instant())!!
        jobs.fail(job.id, attempt, code, null, clock.instant())
        assertEquals(JobStatus.FAILED, jobs.findById(job.id)!!.status)
    }

    private fun item(
        status: ProcessStatus,
        owner: Long = memberId,
        memo: String? = null,
        category: Category? = Category.CONTENT,
        summary: String? = null,
    ): Long = items.put(
        savedItem(memberId = owner, processStatus = status, memo = memo, category = category, summary = summary),
    ).id!!
}
