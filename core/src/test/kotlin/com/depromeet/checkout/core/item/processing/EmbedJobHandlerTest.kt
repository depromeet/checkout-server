package com.depromeet.checkout.core.item.processing

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.item.Category
import com.depromeet.checkout.core.item.CategorySource
import com.depromeet.checkout.core.item.FakeSavedItemRepository
import com.depromeet.checkout.core.item.ItemFailReason
import com.depromeet.checkout.core.item.ItemJobError
import com.depromeet.checkout.core.item.ProcessStatus
import com.depromeet.checkout.core.item.ProcessingDeadline
import com.depromeet.checkout.core.item.SavedItem
import com.depromeet.checkout.core.item.SavedItemEmbedding
import com.depromeet.checkout.core.item.SavedItemInsertResult
import com.depromeet.checkout.core.item.savedItem
import com.depromeet.checkout.core.job.FakeProcessingJobRepository
import com.depromeet.checkout.core.job.JobFailure
import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.job.jobFailure
import com.depromeet.checkout.core.llm.EmbeddingTask
import com.depromeet.checkout.core.llm.FakeEmbeddingClient
import com.depromeet.checkout.core.llm.FakeLlmClient
import com.depromeet.checkout.core.llm.FakeLlmUsageRepository
import com.depromeet.checkout.core.llm.LlmError
import com.depromeet.checkout.core.llm.LlmPurpose
import com.depromeet.checkout.core.llm.LlmService
import com.depromeet.checkout.core.llm.llmUsageSettings
import com.depromeet.checkout.core.member.FakeMemberRepository
import com.depromeet.checkout.core.member.MemberAccountService
import com.depromeet.checkout.core.member.MemberConsentService
import com.depromeet.checkout.core.member.TermsAction
import com.depromeet.checkout.core.member.TermsAgreement
import com.depromeet.checkout.core.member.TermsType
import com.depromeet.checkout.core.member.agreedMember
import com.depromeet.checkout.core.member.aiTransferWithdrawnMember
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.assertThrows
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EmbedJobHandlerTest {
    private val clock = FixedClock(Instant.parse("2026-12-04T03:00:00Z"))
    private val items = FakeSavedItemRepository()
    private val jobs = FakeProcessingJobRepository()
    private val embeddingClient = FakeEmbeddingClient(vectorOf = { floatArrayOf(0.6f, 0.8f) })
    private val usages = FakeLlmUsageRepository()
    private val llmService = LlmService(
        FakeLlmClient(),
        embeddingClient,
        usages,
        MemberAccountService(FakeMemberRepository()),
        llmUsageSettings(memberDailyTokenLimit = 1_000_000, globalDailyTokenLimit = 10_000_000),
        clock,
    )
    private val members = FakeMemberRepository().apply {
        save(agreedMember(id = MEMBER))
        save(aiTransferWithdrawnMember(id = WITHDRAWN_MEMBER))
    }
    private val handler = EmbedJobHandler(
        items,
        jobs,
        llmService,
        MemberConsentService(members),
        ProcessingDeadline(Duration.ofMinutes(5), Duration.ofHours(1)),
        clock,
    )

    @Test
    fun `제목 · 요약 · 주제어 · 메모로 벡터를 만든다`() {
        val item = analyzedItem(summary = "성수동 카페 소개", memo = "주말에 가 볼 곳")
        items.replaceKeywords(item.id!!, listOf("성수동", "카페"), clock.instant())

        handler.handle(jobFor(item))

        val request = embeddingClient.requests.single()
        assertEquals(EmbeddingTask.DOCUMENT, request.task)
        assertEquals("제목", request.title)
        assertEquals("성수동 카페 소개\n주제어: 성수동, 카페\n메모: 주말에 가 볼 곳", request.text)
    }

    @Test
    fun `메모와 함께 담은 이미지는 메모로 벡터를 만들면 정리 완료가 된다`() {
        val image = SavedItem.createImage(MEMBER, UUID.randomUUID(), "거실 인테리어 참고", clock.instant())
        val id = assertIs<SavedItemInsertResult.Inserted>(items.insert(image)).id
        items.startProcessing(id, clock.instant())
        val job = jobs.create(ProcessingJob.create(id, JobType.EMBED, JobReason.INITIAL, clock.instant()))!!

        handler.handle(job).save()

        assertEquals("메모: 거실 인테리어 참고", embeddingClient.requests.single().text)
        assertNotNull(items.findEmbedding(id))
        val saved = items.findById(id)!!
        assertEquals(ProcessStatus.DONE, saved.processStatus)
    }

    @Test
    fun `메모와 함께 담은 이미지의 벡터를 끝내 만들지 못하면 다시 정리할 수 있게 정리 실패가 된다`() {
        val image = SavedItem.createImage(MEMBER, UUID.randomUUID(), "거실 인테리어 참고", clock.instant())
        val id = assertIs<SavedItemInsertResult.Inserted>(items.insert(image)).id
        items.startProcessing(id, clock.instant())
        val job = jobs.create(ProcessingJob.create(id, JobType.EMBED, JobReason.INITIAL, clock.instant()))!!

        handler.onFailed(job, jobFailure(LlmError.LLM_UNAVAILABLE.name, retryable = true))

        val saved = items.findById(id)!!
        assertEquals(ProcessStatus.FAILED to ItemFailReason.TEMPORARY, saved.processStatus to saved.failReason())
        assertEquals(Category.ETC to CategorySource.AI, saved.category to saved.categorySource)
    }

    @Test
    fun `외부 AI 전송 동의를 철회한 회원이면 벡터 없이 건너뛰고 처음 정리 중이던 저장물을 정리 전으로 되돌린다`() {
        val item = analyzedItem(summary = "요약", memo = "메모", memberId = WITHDRAWN_MEMBER)

        val next = handler.handle(jobFor(item)).save()

        assertNull(next)
        assertTrue(embeddingClient.requests.isEmpty())
        assertTrue(usages.all().isEmpty())
        assertNull(items.findEmbedding(item.id!!))
        val saved = items.findById(item.id)!!
        assertEquals(ProcessStatus.PENDING, saved.processStatus)
        assertNull(saved.failCode)
    }

    @Test
    fun `철회로 건너뛴 벡터 작업을 완료하기 전에 다시 동의했으면 정리 중으로 둔 채 같은 벡터 작업을 다시 넣는다`() {
        val item = analyzedItem(summary = "요약", memberId = WITHDRAWN_MEMBER)
        val job = jobFor(item)
        val result = handler.handle(job)
        // 이어 가기(ItemService.resumePendingItems)는 이 저장물이 정리 중이라 찾지 않는다.
        reagree(WITHDRAWN_MEMBER)
        completeJob(job)

        val nextJobId = result.save()

        val next = jobs.findById(nextJobId!!)!!
        assertEquals(item.id, next.savedItemId)
        assertEquals(JobType.EMBED, next.jobType)
        assertEquals(JobReason.INITIAL, next.reason)
        assertEquals(ProcessStatus.PROCESSING, items.findById(item.id!!)!!.processStatus)
    }

    @Test
    fun `다시 정리 중에 메모 벡터 작업을 철회로 건너뛰고 다시 동의해도 정리 전으로 되돌리지 않는다`() {
        // 정리가 끝난 저장물에 메모를 바꾸고(EMBED 대기) 바로 다시 정리를 눌러 분석이 진행 중이다.
        val item = items.put(
            savedItem(
                memberId = WITHDRAWN_MEMBER,
                processStatus = ProcessStatus.PROCESSING,
                summary = "요약",
                memo = "메모",
            ),
        )
        val memoJob = jobFor(item, JobReason.MEMO_CHANGED)
        val retry = jobs.create(ProcessingJob.create(item.id!!, JobType.ANALYZE, JobReason.RETRY, clock.instant()))!!
        val result = handler.handle(memoJob)
        reagree(WITHDRAWN_MEMBER)
        completeJob(memoJob)

        result.save()

        // 진행 중인 다시 정리가 벡터를 다시 만들고 정리 완료로 바꾸도록 정리 중에 둔다.
        assertEquals(ProcessStatus.PROCESSING, items.findById(item.id)!!.processStatus)
        assertEquals(listOf(retry.id), jobs.all().filter { it.jobType == JobType.ANALYZE }.map { it.id })
    }

    @Test
    fun `철회 상태에서 메모를 바꿔 만드는 벡터 작업은 건너뛰고 화면 상태를 바꾸지 않는다`() {
        val item = items.put(
            savedItem(memberId = WITHDRAWN_MEMBER, processStatus = ProcessStatus.DONE, summary = "요약", memo = "메모"),
        )

        val next = handler.handle(jobFor(item, JobReason.MEMO_CHANGED)).save()

        assertNull(next)
        assertTrue(embeddingClient.requests.isEmpty())
        assertEquals(ProcessStatus.DONE, items.findById(item.id!!)!!.processStatus)
        assertEquals(1, jobs.all().size)
    }

    @Test
    fun `철회 상태에서 메모를 지워 남는 내용이 없으면 외부 호출 없이 예전 벡터를 지운다`() {
        val item = items.put(
            savedItem(
                memberId = WITHDRAWN_MEMBER,
                processStatus = ProcessStatus.DONE,
                summary = null,
                memo = null,
                version = 2,
            ),
        )
        items.saveEmbedding(
            SavedItemEmbedding(item.id!!, WITHDRAWN_MEMBER, floatArrayOf(1f, 0f), "embed-model", 1, clock.instant()),
        )

        val next = handler.handle(jobFor(item, JobReason.MEMO_CHANGED)).save()

        assertNull(next)
        assertNull(items.findEmbedding(item.id))
        assertTrue(embeddingClient.requests.isEmpty())
        assertTrue(usages.all().isEmpty())
        assertEquals(ProcessStatus.DONE, items.findById(item.id)!!.processStatus)
        assertEquals(1, jobs.all().size)
    }

    @Test
    fun `철회 상태에서 내용이 남은 저장물의 벡터는 지우지 않는다`() {
        val item = items.put(
            savedItem(
                memberId = WITHDRAWN_MEMBER,
                processStatus = ProcessStatus.DONE,
                summary = "요약",
                memo = null,
                version = 2,
            ),
        )
        items.saveEmbedding(
            SavedItemEmbedding(item.id!!, WITHDRAWN_MEMBER, floatArrayOf(1f, 0f), "embed-model", 1, clock.instant()),
        )

        handler.handle(jobFor(item, JobReason.MEMO_CHANGED)).save()

        assertEquals(1, assertNotNull(items.findEmbedding(item.id)).savedItemVersion)
        assertTrue(embeddingClient.requests.isEmpty())
    }

    @Test
    fun `벡터를 저장하고 처음 정리 중인 저장물은 정리 완료가 된다`() {
        val item = analyzedItem(summary = "요약", version = 1)

        val next = handler.handle(jobFor(item)).save()

        assertNull(next)
        val embedding = items.findEmbedding(item.id!!)!!
        assertContentEquals(floatArrayOf(0.6f, 0.8f), embedding.vector)
        assertEquals(item.memberId, embedding.memberId)
        assertEquals(1, embedding.savedItemVersion)
        assertEquals(FakeEmbeddingClient.MODEL, embedding.embeddingModel)
        assertEquals(ProcessStatus.DONE, items.findById(item.id)!!.processStatus)
    }

    @Test
    fun `다음 릴리스가 만든 자동으로 한 번 더 하는 정리의 벡터도 저장하면 정리 완료가 된다`() {
        val item = items.put(savedItem(memberId = MEMBER, processStatus = ProcessStatus.PROCESSING, summary = "요약"))

        handler.handle(ProcessingJob.create(item.id!!, JobType.EMBED, JobReason.AUTO_RETRY, clock.instant())).save()

        assertEquals(ProcessStatus.DONE, items.findById(item.id)!!.processStatus)
    }

    @Test
    fun `메모만 있으면 메모로 벡터를 만든다`() {
        val item = analyzedItem(summary = null, memo = "친구가 추천한 맛집")

        handler.handle(jobFor(item)).save()

        assertEquals("메모: 친구가 추천한 맛집", embeddingClient.requests.single().text)
        assertTrue(items.findEmbedding(item.id!!) != null)
    }

    @Test
    fun `요약도 메모도 없으면 벡터 없이 정리 완료가 된다`() {
        val item = analyzedItem(summary = null, memo = null)
        items.replaceKeywords(item.id!!, listOf("주제어"), clock.instant())

        handler.handle(jobFor(item)).save()

        assertTrue(embeddingClient.requests.isEmpty())
        assertNull(items.findEmbedding(item.id))
        assertEquals(ProcessStatus.DONE, items.findById(item.id)!!.processStatus)
    }

    @Test
    fun `요약도 메모도 없는 저장물의 벡터를 지울 때 더 새 버전으로 만든 벡터는 남긴다`() {
        // 결과를 저장할 때 읽은 저장물(version 2, 내용 없음)보다 새 버전으로 만든 벡터가 이미 있다.
        val item = items.put(
            savedItem(memberId = MEMBER, processStatus = ProcessStatus.DONE, summary = null, version = 2),
        )
        items.saveEmbedding(
            SavedItemEmbedding(item.id!!, MEMBER, floatArrayOf(1f, 0f), "embed-model", 3, clock.instant()),
        )

        handler.handle(jobFor(item, JobReason.MEMO_CHANGED)).save()

        assertEquals(3, assertNotNull(items.findEmbedding(item.id)).savedItemVersion)
    }

    @Test
    fun `벡터를 만드는 동안 요약이 바뀌어 저장을 건너뛴 작업은 정리 중인 저장물을 정리 완료로 바꾸지 않는다`() {
        val item = analyzedItem(summary = null, memo = "메모")
        val result = handler.handle(jobFor(item, JobReason.MEMO_CHANGED))
        // 결과를 저장하기 전에 다시 정리의 분석이 끝나 요약이 생겼다. 정리 마무리는 그 분석이 만든 벡터 작업이 맡는다.
        items.put(item.copy(summary = "새 요약", version = item.version + 1))

        result.save()

        assertNull(items.findEmbedding(item.id!!))
        assertEquals(ProcessStatus.PROCESSING, items.findById(item.id)!!.processStatus)
    }

    @Test
    fun `결과를 저장할 때 저장물을 잠그고 읽는다`() {
        val item = analyzedItem(summary = "요약")

        handler.handle(jobFor(item)).save()

        assertEquals(listOf(item.id), items.lockedIds)
    }

    @Test
    fun `메모를 바꿔 만든 벡터는 화면 상태를 바꾸지 않는다`() {
        val item = items.put(savedItem(processStatus = ProcessStatus.FAILED, summary = null, memo = "메모"))

        handler.handle(jobFor(item, JobReason.MEMO_CHANGED)).save()

        assertTrue(items.findEmbedding(item.id!!) != null)
        assertEquals(ProcessStatus.FAILED, items.findById(item.id)!!.processStatus)
    }

    @Test
    fun `사용량을 작업 번호로 기록한다`() {
        val item = analyzedItem(summary = "요약")
        val job = jobFor(item)

        handler.handle(job)

        val usage = usages.all().single()
        assertEquals(LlmPurpose.EMBED, usage.purpose)
        assertEquals(job.id, usage.processingJobId)
    }

    @Test
    fun `지워진 저장물이면 부르지 않고 ITEM_DELETED 로 끝낸다`() {
        val item = items.put(savedItem(summary = "요약", deletedAt = clock.instant()))

        val failure = assertThrows<JobFailure> { handler.handle(jobFor(item)) }

        assertEquals(ItemJobError.ITEM_DELETED.name, failure.errorCode)
        assertFalse(failure.retryable)
        assertTrue(embeddingClient.requests.isEmpty())
    }

    @Test
    fun `저장 전에 지워졌으면 벡터를 저장하지 않는다`() {
        val item = analyzedItem(summary = "요약")
        val result = handler.handle(jobFor(item))
        items.delete(item.id!!, clock.instant())

        val failure = assertThrows<JobFailure> { result.save() }

        assertEquals(ItemJobError.ITEM_DELETED.name, failure.errorCode)
        assertNull(items.findEmbedding(item.id))
    }

    @Test
    fun `사용량 상한에 걸리면 다시 시도하지 않는 실패다`() {
        val item = analyzedItem(summary = "요약")
        embeddingClient.failWith = AppException(LlmError.LLM_LIMIT_EXCEEDED)

        val failure = assertThrows<JobFailure> { handler.handle(jobFor(item)) }

        assertEquals(LlmError.LLM_LIMIT_EXCEEDED.name, failure.errorCode)
        assertFalse(failure.retryable)
    }

    @Test
    fun `임베딩 연결 실패는 다시 시도할 실패다`() {
        val item = analyzedItem(summary = "요약")
        embeddingClient.failWith = AppException(LlmError.LLM_UNAVAILABLE)

        val failure = assertThrows<JobFailure> { handler.handle(jobFor(item)) }

        assertTrue(failure.retryable)
    }

    @Test
    fun `처음 정리의 벡터 만들기가 실패로 끝나면 정리 실패가 된다`() {
        val limited = analyzedItem(summary = "요약")
        val broken = analyzedItem(summary = "요약")

        handler.onFailed(jobFor(limited), jobFailure(LlmError.LLM_LIMIT_EXCEEDED.name, retryable = false))
        handler.onFailed(jobFor(broken), jobFailure(LlmError.LLM_UNAVAILABLE.name, retryable = true))

        assertEquals(ItemFailReason.DAILY_LIMIT, items.findById(limited.id!!)!!.failCode)
        assertEquals(Category.CONTENT, items.findById(limited.id)!!.category)
        assertEquals(ProcessStatus.FAILED, items.findById(broken.id!!)!!.processStatus)
        assertEquals(ItemFailReason.TEMPORARY, items.findById(broken.id)!!.failCode)
    }

    /**
     * 정리 중인 저장물에서 벡터 작업이 끝날 때의 화면 상태. 사유 × 같은 저장물에 진행 중인 정리 작업 × 결과의 모든 조합이다.
     * 결과의 철회는 외부 AI 로 보낼 수 없어 건너뛴 경우([pauseForAiTransferWithdrawal])다. 성공 · 실패 · 철회가 같은 기준으로
     * 정리를 마무리하는지 본다: 마무리하면 정리 완료 · 정리 실패 · 정리 전, 마무리하지 않으면 정리 중 유지.
     * 정리 중으로 남기는 칸은 진행 중인 정리 작업이 있을 때뿐이고, 그 작업(처음 정리 · 다시 정리)이 마무리한다.
     * 정리 중인 저장물에는 재분류를 요청할 수 없어서, 진행 중인 정리 작업은 처음 정리 · 다시 정리다.
     */
    @TestFactory
    fun `정리 중인 저장물의 벡터 작업이 끝날 때의 화면 상태`(): List<DynamicTest> {
        val cases = listOf(
            row(JobReason.INITIAL, analyzeActive = false, Outcome.SUCCESS, ProcessStatus.DONE),
            row(JobReason.INITIAL, analyzeActive = false, Outcome.FAILURE, ProcessStatus.FAILED),
            row(JobReason.INITIAL, analyzeActive = false, Outcome.WITHDRAWN, ProcessStatus.PENDING),
            row(JobReason.INITIAL, analyzeActive = true, Outcome.SUCCESS, ProcessStatus.DONE),
            row(JobReason.INITIAL, analyzeActive = true, Outcome.FAILURE, ProcessStatus.FAILED),
            row(JobReason.INITIAL, analyzeActive = true, Outcome.WITHDRAWN, ProcessStatus.PENDING),
            row(JobReason.RETRY, analyzeActive = false, Outcome.SUCCESS, ProcessStatus.DONE),
            row(JobReason.RETRY, analyzeActive = false, Outcome.FAILURE, ProcessStatus.FAILED),
            row(JobReason.RETRY, analyzeActive = false, Outcome.WITHDRAWN, ProcessStatus.PENDING),
            row(JobReason.RETRY, analyzeActive = true, Outcome.SUCCESS, ProcessStatus.DONE),
            row(JobReason.RETRY, analyzeActive = true, Outcome.FAILURE, ProcessStatus.FAILED),
            row(JobReason.RETRY, analyzeActive = true, Outcome.WITHDRAWN, ProcessStatus.PENDING),
            row(JobReason.MEMO_CHANGED, analyzeActive = false, Outcome.SUCCESS, ProcessStatus.DONE),
            row(JobReason.MEMO_CHANGED, analyzeActive = false, Outcome.FAILURE, ProcessStatus.FAILED),
            row(JobReason.MEMO_CHANGED, analyzeActive = false, Outcome.WITHDRAWN, ProcessStatus.PENDING),
            row(JobReason.MEMO_CHANGED, analyzeActive = true, Outcome.SUCCESS, ProcessStatus.PROCESSING),
            row(JobReason.MEMO_CHANGED, analyzeActive = true, Outcome.FAILURE, ProcessStatus.PROCESSING),
            row(JobReason.MEMO_CHANGED, analyzeActive = true, Outcome.WITHDRAWN, ProcessStatus.PROCESSING),
            row(JobReason.CATEGORY_CHANGED, analyzeActive = false, Outcome.SUCCESS, ProcessStatus.DONE),
            row(JobReason.CATEGORY_CHANGED, analyzeActive = false, Outcome.FAILURE, ProcessStatus.FAILED),
            row(JobReason.CATEGORY_CHANGED, analyzeActive = false, Outcome.WITHDRAWN, ProcessStatus.PENDING),
            row(JobReason.CATEGORY_CHANGED, analyzeActive = true, Outcome.SUCCESS, ProcessStatus.PROCESSING),
            row(JobReason.CATEGORY_CHANGED, analyzeActive = true, Outcome.FAILURE, ProcessStatus.PROCESSING),
            row(JobReason.CATEGORY_CHANGED, analyzeActive = true, Outcome.WITHDRAWN, ProcessStatus.PROCESSING),
        )
        return cases.map { case ->
            val analyze = if (case.analyzeActive) "진행 중인 정리 작업 있음" else "진행 중인 정리 작업 없음"
            DynamicTest.dynamicTest("${case.reason} · $analyze · ${case.outcome.label} → ${case.expected}") {
                val memberId = if (case.outcome == Outcome.WITHDRAWN) WITHDRAWN_MEMBER else MEMBER
                val item = analyzedItem(summary = "요약", memo = "메모", memberId = memberId)
                if (case.analyzeActive) {
                    jobs.create(ProcessingJob.create(item.id!!, JobType.ANALYZE, JobReason.RETRY, clock.instant()))
                }
                val job = jobFor(item, case.reason)

                when (case.outcome) {
                    Outcome.SUCCESS, Outcome.WITHDRAWN -> handler.handle(job).save()
                    Outcome.FAILURE -> handler.onFailed(
                        job,
                        jobFailure(LlmError.LLM_UNAVAILABLE.name, retryable = true),
                    )
                }

                assertEquals(case.expected, items.findById(item.id!!)!!.processStatus)
            }
        }
    }

    private enum class Outcome(val label: String) {
        SUCCESS("성공"),
        FAILURE("실패"),
        WITHDRAWN("철회로 건너뜀"),
    }

    private data class Case(
        val reason: JobReason,
        val analyzeActive: Boolean,
        val outcome: Outcome,
        val expected: ProcessStatus,
    )

    private fun row(reason: JobReason, analyzeActive: Boolean, outcome: Outcome, expected: ProcessStatus) =
        Case(reason, analyzeActive, outcome, expected)

    @Test
    fun `다시 정리의 벡터 작업이 대기 중인 메모 벡터 작업에 막혀도 메모 벡터 작업이 정리 완료로 끝낸다`() {
        // 정리 완료 저장물에 메모를 바꿔 벡터 작업이 대기 중일 때 다시 정리가 먼저 끝나, 다시 정리의 벡터 작업이 생기지 않았다.
        val item = analyzedItem(summary = "요약", memo = "메모")
        val memoJob = jobFor(item, JobReason.MEMO_CHANGED)
        val retry = jobs.create(ProcessingJob.create(item.id!!, JobType.ANALYZE, JobReason.RETRY, clock.instant()))!!
        completeJob(retry)
        assertNull(jobs.create(ProcessingJob.create(item.id, JobType.EMBED, JobReason.RETRY, clock.instant())))

        handler.handle(memoJob).save()

        assertEquals(ProcessStatus.DONE, items.findById(item.id)!!.processStatus)
    }

    @Test
    fun `정리가 끝난 저장물의 벡터 만들기가 실패해도 화면 상태는 그대로다`() {
        val item = items.put(savedItem(processStatus = ProcessStatus.DONE, summary = "요약"))

        handler.onFailed(
            jobFor(item, JobReason.MEMO_CHANGED),
            jobFailure(LlmError.LLM_UNAVAILABLE.name, retryable = true),
        )

        assertEquals(ProcessStatus.DONE, items.findById(item.id!!)!!.processStatus)
    }

    @Test
    fun `카테고리가 있는 정리 실패 저장물의 다시 정리 벡터를 저장하면 정리 완료가 되고 카테고리는 그대로다`() {
        val item = failedWithCategory()

        handler.handle(jobFor(item, JobReason.RETRY)).save()

        val saved = items.findById(item.id!!)!!
        assertEquals(ProcessStatus.DONE, saved.processStatus)
        assertNull(saved.failCode)
        assertEquals(Category.ETC, saved.category)
        assertNotNull(items.findEmbedding(item.id))
    }

    @Test
    fun `카테고리가 있는 정리 실패 저장물의 다시 정리 벡터가 끝내 실패하면 정리 실패 그대로 실패 원인만 바꾼다`() {
        val item = failedWithCategory()

        handler.onFailed(
            jobFor(item, JobReason.RETRY),
            jobFailure(LlmError.LLM_LIMIT_EXCEEDED.name, retryable = false),
        )

        val saved = items.findById(item.id!!)!!
        assertEquals(ProcessStatus.FAILED, saved.processStatus)
        assertEquals(ItemFailReason.DAILY_LIMIT, saved.failCode)
    }

    @Test
    fun `카테고리가 있는 정리 실패 저장물의 다시 정리 벡터를 요청한 뒤 철회했으면 결과 없이 끝나고 다시 동의해도 이어 가지 않는다`() {
        val item = failedWithCategory()
        val job = jobFor(item, JobReason.RETRY)
        clock.advance(Duration.ofSeconds(1))
        withdraw(MEMBER)
        clock.advance(Duration.ofSeconds(1))
        reagree(MEMBER)

        val failure = assertThrows<JobFailure> { handler.handle(job) }
        handler.onFailed(job, failure)

        assertEquals(ItemJobError.RETRY_WITHDRAWN.name, failure.errorCode)
        assertFalse(failure.retryable)
        val saved = items.findById(item.id!!)!!
        assertEquals(ProcessStatus.FAILED, saved.processStatus)
        assertEquals(ItemFailReason.TEMPORARY, saved.failCode)
        assertNull(items.findEmbedding(item.id))
        assertEquals(listOf(job.id), jobs.all().map { it.id })
    }

    @Test
    fun `카테고리가 있는 정리 실패 저장물의 다시 정리 벡터를 만드는 동안 철회하면 저장하지 않는다`() {
        val item = failedWithCategory()
        val result = handler.handle(jobFor(item, JobReason.RETRY))
        clock.advance(Duration.ofSeconds(1))
        withdraw(MEMBER)

        val failure = assertThrows<JobFailure> { result.save() }

        assertEquals(ItemJobError.RETRY_WITHDRAWN.name, failure.errorCode)
        assertEquals(ProcessStatus.FAILED, items.findById(item.id!!)!!.processStatus)
        assertNull(items.findEmbedding(item.id))
    }

    @Test
    fun `카테고리가 있는 정리 실패 저장물의 다시 정리 벡터가 대기 중인 메모 벡터 작업에 막혀도 메모 벡터 작업이 정리 완료로 끝낸다`() {
        val item = failedWithCategory()
        val memoJob = jobFor(item, JobReason.MEMO_CHANGED)
        val retry = jobs.create(ProcessingJob.create(item.id!!, JobType.ANALYZE, JobReason.RETRY, clock.instant()))!!
        completeJob(retry)
        assertNull(jobs.create(ProcessingJob.create(item.id, JobType.EMBED, JobReason.RETRY, clock.instant())))

        handler.handle(memoJob).save()

        assertEquals(ProcessStatus.DONE, items.findById(item.id)!!.processStatus)
    }

    @Test
    fun `카테고리가 있는 정리 실패 저장물의 메모 벡터는 성공한 다시 정리가 없으면 화면 상태를 바꾸지 않는다`() {
        val item = failedWithCategory()
        val retry = jobs.create(ProcessingJob.create(item.id!!, JobType.ANALYZE, JobReason.RETRY, clock.instant()))!!
        jobs.failUnfinished(retry.id!!, "LINK_TIMEOUT", null, clock.instant())

        handler.handle(jobFor(item, JobReason.MEMO_CHANGED)).save()

        assertEquals(ProcessStatus.FAILED, items.findById(item.id)!!.processStatus)
    }

    @Test
    fun `카테고리가 있는 정리 실패 저장물의 메모 벡터를 철회로 건너뛰어도 정리 전으로 두지 않는다`() {
        val item = failedWithCategory(memberId = WITHDRAWN_MEMBER)
        val retry = jobs.create(ProcessingJob.create(item.id!!, JobType.ANALYZE, JobReason.RETRY, clock.instant()))!!
        completeJob(retry)
        val memoJob = jobFor(item, JobReason.MEMO_CHANGED)
        val result = handler.handle(memoJob)
        completeJob(memoJob)

        result.save()

        assertEquals(ProcessStatus.FAILED, items.findById(item.id)!!.processStatus)
    }

    @Test
    fun `카테고리가 있는 정리 실패 저장물의 다시 정리 벡터를 만드는 동안 메모를 고치면 메모 벡터 작업이 정리 완료로 끝낸다`() {
        val item = failedWithCategory()
        val retry = jobs.create(ProcessingJob.create(item.id!!, JobType.ANALYZE, JobReason.RETRY, clock.instant()))!!
        completeJob(retry)
        val retryEmbed = jobFor(item, JobReason.RETRY)
        jobs.start(retryEmbed.id!!, clock.instant(), clock.instant())
        val result = handler.handle(retryEmbed)
        items.updateMemo(item.id, "고친 메모", clock.instant())
        val memoJob = jobFor(item, JobReason.MEMO_CHANGED)

        result.save()
        val afterRetryEmbed = items.findById(item.id)!!.processStatus
        handler.handle(memoJob).save()

        assertEquals(ProcessStatus.FAILED, afterRetryEmbed)
        assertEquals(ProcessStatus.DONE, items.findById(item.id)!!.processStatus)
    }

    @Test
    fun `다시 정리를 마무리하는 메모 벡터 작업은 다시 정리를 요청한 뒤 철회했으면 다시 동의해도 정리 완료로 바꾸지 않는다`() {
        val item = failedWithCategory()
        val retry = jobs.create(ProcessingJob.create(item.id!!, JobType.ANALYZE, JobReason.RETRY, clock.instant()))!!
        completeJob(retry)
        clock.advance(Duration.ofSeconds(1))
        withdraw(MEMBER)
        clock.advance(Duration.ofSeconds(1))
        reagree(MEMBER)

        handler.handle(jobFor(item, JobReason.MEMO_CHANGED)).save()

        val saved = items.findById(item.id)!!
        assertEquals(ProcessStatus.FAILED, saved.processStatus)
        assertEquals(ItemFailReason.TEMPORARY, saved.failCode)
    }

    @Test
    fun `다시 정리를 마무리하는 메모 벡터 작업이 실패해도 다시 정리를 요청한 뒤 철회했으면 실패 원인을 바꾸지 않는다`() {
        val item = failedWithCategory()
        val retry = jobs.create(ProcessingJob.create(item.id!!, JobType.ANALYZE, JobReason.RETRY, clock.instant()))!!
        completeJob(retry)
        clock.advance(Duration.ofSeconds(1))
        withdraw(MEMBER)

        handler.onFailed(
            jobFor(item, JobReason.MEMO_CHANGED),
            jobFailure(LlmError.LLM_LIMIT_EXCEEDED.name, retryable = false),
        )

        assertEquals(ItemFailReason.TEMPORARY, items.findById(item.id)!!.failCode)
    }

    @Test
    fun `메모가 있고 AI 가 고른 기타인 저장물의 벡터가 끝내 실패하면 메모 자동 분류와 메모 벡터 작업을 만들고 정리 실패로 바꾼다`() {
        val first = items.put(processingItem(Category.ETC, CategorySource.AI, memo = "나트랑 숙소"))
        val retried = failedWithCategory()

        val firstNext = failEmbed(first, JobReason.INITIAL)
        val retriedNext = failEmbed(retried, JobReason.RETRY)

        val expected = listOf(
            JobType.ANALYZE to JobReason.MEMO_CLASSIFY,
            JobType.EMBED to JobReason.MEMO_CHANGED,
        )
        assertEquals(expected, firstNext.map { it.jobType to it.reason })
        assertEquals(expected, retriedNext.map { it.jobType to it.reason })
        assertEquals(ProcessStatus.FAILED, items.findById(first.id!!)!!.processStatus)
        assertEquals(ProcessStatus.FAILED, items.findById(retried.id!!)!!.processStatus)
    }

    @Test
    fun `벡터가 끝내 실패하면 메모 자동 분류 작업을 만든 뒤에 정리 실패로 바꾼다`() {
        val item = items.put(processingItem(Category.ETC, CategorySource.AI, memo = "나트랑 숙소"))
        var latestWhenFailed: ProcessingJob? = null
        items.beforeUpdateProcessStatus = { id, status ->
            if (status == ProcessStatus.FAILED) latestWhenFailed = jobs.findLatestAnalyze(id)
        }

        failEmbed(item, JobReason.INITIAL)

        assertEquals(JobReason.MEMO_CLASSIFY, latestWhenFailed?.reason)
    }

    @Test
    fun `메모가 없거나 기타가 아닌 카테고리가 있거나 직접 골랐으면 벡터가 끝내 실패해도 작업을 만들지 않는다`() {
        val excluded = listOf(
            processingItem(Category.ETC, CategorySource.AI, memo = null),
            processingItem(Category.PLACE, CategorySource.AI, memo = "나트랑 숙소"),
            processingItem(Category.ETC, CategorySource.USER, memo = "나트랑 숙소"),
        ).map { items.put(it) }

        val next = excluded.flatMap { failEmbed(it, JobReason.INITIAL) }

        assertTrue(next.isEmpty())
        assertTrue(excluded.all { items.findById(it.id!!)!!.processStatus == ProcessStatus.FAILED })
    }

    @Test
    fun `정리를 마무리하지 않는 메모 벡터 작업이 실패하면 메모 자동 분류를 다시 만들지 않는다`() {
        val item = failedWithCategory()
        jobs.create(ProcessingJob.create(item.id!!, JobType.ANALYZE, JobReason.MEMO_CLASSIFY, clock.instant()))

        val next = failEmbed(item, JobReason.MEMO_CHANGED)

        assertTrue(next.isEmpty())
    }

    @Test
    fun `마감이 지난 다시 정리의 벡터를 저장하면 벡터는 두고 메모 자동 분류 작업만 이어서 만든다`() {
        val item = failedWithCategory()
        completeJob(jobs.create(ProcessingJob.create(item.id!!, JobType.ANALYZE, JobReason.RETRY, clock.instant()))!!)
        clock.advance(Duration.ofMinutes(5))
        val job = jobs.create(jobs.findLatestAnalyze(item.id!!)!!.followUp(JobType.EMBED, clock.instant()))!!
        val result = handler.handle(job)
        completeJob(job)

        val next = result.save()

        val created = jobs.findById(assertNotNull(next))!!
        assertEquals(JobType.ANALYZE to JobReason.MEMO_CLASSIFY, created.jobType to created.reason)
        assertEquals(ProcessStatus.FAILED, items.findById(item.id)!!.processStatus)
        assertNotNull(items.findEmbedding(item.id))
        assertTrue(jobs.all().none { it.reason == JobReason.MEMO_CHANGED })
    }

    @Test
    fun `메모가 있어도 기타가 아닌 카테고리가 있으면 마감이 지난 다시 정리의 벡터를 저장할 때 메모 자동 분류를 만들지 않는다`() {
        val item = failedWithCategory(category = Category.PLACE)
        completeJob(jobs.create(ProcessingJob.create(item.id!!, JobType.ANALYZE, JobReason.RETRY, clock.instant()))!!)
        clock.advance(Duration.ofMinutes(5))
        val job = jobs.create(jobs.findLatestAnalyze(item.id!!)!!.followUp(JobType.EMBED, clock.instant()))!!
        val result = handler.handle(job)
        completeJob(job)

        val next = result.save()

        assertNull(next)
        assertEquals(ProcessStatus.FAILED, items.findById(item.id)!!.processStatus)
        assertEquals(JobReason.RETRY, jobs.findLatestAnalyze(item.id)!!.reason)
    }

    /** 벡터 작업이 외부 장애로 끝내 실패했을 때 이어서 발행할 작업. 서비스처럼 작업을 실패로 끝낸 뒤 부른다. */
    private fun failEmbed(item: SavedItem, reason: JobReason): List<ProcessingJob> {
        val job = jobFor(item, reason)
        jobs.failUnfinished(job.id!!, LlmError.LLM_UNAVAILABLE.name, null, clock.instant())
        return handler.onFailed(job, jobFailure(LlmError.LLM_UNAVAILABLE.name, retryable = true))
            .map { jobs.findById(it)!! }
    }

    private fun processingItem(category: Category, source: CategorySource, memo: String?): SavedItem = savedItem(
        memberId = MEMBER,
        processStatus = ProcessStatus.PROCESSING,
        category = category,
        categorySource = source,
        summary = "요약",
        memo = memo,
    )

    /** AI 가 카테고리를 고른(기본은 기타) 정리 실패 저장물. 다시 정리 작업이 원문 결과(요약)를 저장한 뒤다. */
    private fun failedWithCategory(memberId: Long = MEMBER, category: Category = Category.ETC): SavedItem = items.put(
        savedItem(
            memberId = memberId,
            processStatus = ProcessStatus.FAILED,
            failCode = ItemFailReason.TEMPORARY,
            category = category,
            categorySource = CategorySource.AI,
            summary = "요약",
            memo = "메모",
            version = 1,
        ),
    )

    private fun withdraw(memberId: Long) {
        val withdrawn =
            TermsAgreement(
                TermsType.AI_TRANSFER,
                TermsType.AI_TRANSFER.currentVersion,
                TermsAction.WITHDRAWN,
                clock.instant(),
            )
        members.appendTermsAgreements(memberId, listOf(withdrawn), clock.instant())
    }

    private fun analyzedItem(
        summary: String?,
        memo: String? = null,
        version: Long = 1,
        memberId: Long = MEMBER,
    ): SavedItem = items.put(
        savedItem(
            memberId = memberId,
            processStatus = ProcessStatus.PROCESSING,
            summary = summary,
            memo = memo,
            version = version,
        ),
    )

    private fun jobFor(item: SavedItem, reason: JobReason = JobReason.INITIAL): ProcessingJob =
        jobs.create(ProcessingJob.create(item.id!!, JobType.EMBED, reason, clock.instant()))!!

    private fun completeJob(job: ProcessingJob) {
        val attempt = jobs.start(job.id!!, clock.instant(), clock.instant())!!
        jobs.complete(job.id, attempt, clock.instant())
    }

    private fun reagree(memberId: Long) {
        val agreed =
            TermsAgreement(
                TermsType.AI_TRANSFER,
                TermsType.AI_TRANSFER.currentVersion,
                TermsAction.AGREED,
                clock.instant(),
            )
        members.appendTermsAgreements(memberId, listOf(agreed), clock.instant())
    }

    companion object {
        /** 저장물 픽스처의 기본 회원. 모든 약관에 동의했다. */
        private const val MEMBER = 1L
        private const val WITHDRAWN_MEMBER = 2L
    }
}
