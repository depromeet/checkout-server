package com.depromeet.checkout.core.item.processing

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.image.FakeImageStorage
import com.depromeet.checkout.core.item.AnalysisResult
import com.depromeet.checkout.core.item.Category
import com.depromeet.checkout.core.item.CategorySource
import com.depromeet.checkout.core.item.FakeSavedItemRepository
import com.depromeet.checkout.core.item.ItemError
import com.depromeet.checkout.core.item.ItemFailReason
import com.depromeet.checkout.core.item.ItemJobError
import com.depromeet.checkout.core.item.ProcessStatus
import com.depromeet.checkout.core.item.SavedItem
import com.depromeet.checkout.core.item.savedItem
import com.depromeet.checkout.core.job.FakeProcessingJobRepository
import com.depromeet.checkout.core.job.JobFailure
import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobStatus
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.job.jobFailure
import com.depromeet.checkout.core.link.CollectLevel
import com.depromeet.checkout.core.link.FakeLinkContentFetcher
import com.depromeet.checkout.core.link.FetchMiss
import com.depromeet.checkout.core.link.LinkError
import com.depromeet.checkout.core.link.fetchedLink
import com.depromeet.checkout.core.llm.LlmError
import com.depromeet.checkout.core.member.FakeMemberRepository
import com.depromeet.checkout.core.member.MemberConsentService
import com.depromeet.checkout.core.member.TermsAction
import com.depromeet.checkout.core.member.TermsAgreement
import com.depromeet.checkout.core.member.TermsType
import com.depromeet.checkout.core.member.agreedMember
import com.depromeet.checkout.core.member.aiTransferWithdrawnMember
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@ExtendWith(OutputCaptureExtension::class)
class AnalyzeJobHandlerTest {
    private val clock = FixedClock(Instant.parse("2026-12-04T03:00:00Z"))
    private val items = FakeSavedItemRepository()
    private val jobs = FakeProcessingJobRepository()
    private val fetcher = FakeLinkContentFetcher()
    private val analyzer = FakeItemAnalyzer()
    private val members = FakeMemberRepository().apply {
        save(agreedMember(id = MEMBER))
        save(aiTransferWithdrawnMember(id = WITHDRAWN_MEMBER))
    }
    private val handler =
        AnalyzeJobHandler(items, jobs, fetcher, analyzer, MemberConsentService(members), FakeImageStorage(), clock)

    @Test
    fun `처음 정리를 시작하면 저장물이 정리 중이 된다`() {
        val item = pendingItem()

        handler.onStart(jobFor(item))

        assertEquals(ProcessStatus.PROCESSING, items.findById(item.id!!)!!.processStatus)
    }

    @Test
    fun `자동으로 한 번 더 하는 정리도 처음 정리처럼 정리 중이 되고 벡터 작업에 넘긴다`() {
        val item = pendingItem()
        val job = jobFor(item, JobReason.AUTO_RETRY)

        handler.onStart(job)
        val nextJobId = handler.handle(job).save()

        assertEquals(ProcessStatus.PROCESSING, items.findById(item.id!!)!!.processStatus)
        val embed = jobs.findById(nextJobId!!)!!
        assertEquals(JobType.EMBED to JobReason.AUTO_RETRY, embed.jobType to embed.reason)
    }

    @Test
    fun `이미지의 처음 정리는 원문을 받지 않고 메모로 카테고리를 고른 뒤 벡터 작업에 넘긴다`() {
        val item = items.put(imageItem(memo = "맛집"))
        val job = jobFor(item)
        handler.onStart(job)

        val next = handler.handle(job).save()

        assertTrue(fetcher.requests.isEmpty())
        val request = analyzer.requests.single()
        assertEquals(null to "맛집", request.url to request.memo)
        val saved = items.findById(item.id!!)!!
        assertEquals(CategorySource.AI, saved.categorySource)
        assertEquals(
            Triple("이미지", null, ProcessStatus.PROCESSING),
            Triple(saved.title, saved.summary, saved.processStatus),
        )
        val embed = jobs.findById(next!!)!!
        assertEquals(JobType.EMBED to JobReason.INITIAL, embed.jobType to embed.reason)
    }

    @Test
    fun `정리 실패한 이미지의 메모를 지우고 다시 정리해도 멈추지 않고 벡터 작업에 넘긴다`() {
        val item = items.put(imageItem(memo = null))

        val next = handler.handle(jobFor(item, JobReason.RETRY)).save()

        assertTrue(fetcher.requests.isEmpty() && analyzer.requests.isEmpty())
        assertEquals(JobType.EMBED, jobs.findById(next!!)!!.jobType)
    }

    private fun imageItem(memo: String?) = savedItem(
        imageId = UUID.randomUUID(),
        title = "이미지",
        category = null,
        memo = memo,
        processStatus = ProcessStatus.PENDING,
    )

    @Test
    fun `이미지 재분류는 원문을 받지 않고 메모로만 카테고리를 고른다`() {
        val item = items.put(savedItem(imageId = UUID.randomUUID(), title = "이미지", category = null, memo = "맛집"))

        val job = jobFor(item, JobReason.CATEGORY_CHANGED)
        handler.handle(job).save()

        assertTrue(fetcher.requests.isEmpty())
        val request = analyzer.requests.single()
        assertEquals(null to "맛집", request.url to request.memo)
        val saved = items.findById(item.id!!)!!
        assertEquals(CategorySource.AI, saved.categorySource)
        assertEquals("이미지", saved.title)
    }

    @Test
    fun `메모가 없는 이미지의 재분류는 분석하지 않고 기타로 끝난다`() {
        val item = items.put(savedItem(imageId = UUID.randomUUID(), category = null))

        handler.handle(jobFor(item, JobReason.CATEGORY_CHANGED)).save()

        assertTrue(fetcher.requests.isEmpty() && analyzer.requests.isEmpty())
        val saved = items.findById(item.id!!)!!
        assertEquals(Category.ETC to CategorySource.AI, saved.category to saved.categorySource)
    }

    @Test
    fun `재분류 작업은 시작해도 화면 상태를 바꾸지 않는다`() {
        val item = items.put(savedItem(processStatus = ProcessStatus.DONE))

        handler.onStart(jobFor(item, JobReason.CATEGORY_CHANGED))

        assertEquals(ProcessStatus.DONE, items.findById(item.id!!)!!.processStatus)
    }

    @Test
    fun `자동 분류 작업은 정리 전 저장물이어도 시작할 때 정리 중으로 바꾸지 않는다`() {
        listOf(JobReason.CATEGORY_CHANGED, JobReason.MEMO_CLASSIFY).forEach { reason ->
            val item = pendingItem()

            handler.onStart(jobFor(item, reason))

            assertEquals(ProcessStatus.PENDING, items.findById(item.id!!)!!.processStatus, "$reason")
        }
    }

    @Test
    fun `외부 AI 전송 동의를 철회한 회원이면 수집 · 분석 없이 건너뛰고 정리 전에 그대로 둔다`() {
        val item = pendingItem(memberId = WITHDRAWN_MEMBER)
        val job = jobFor(item)
        handler.onStart(job)

        val nextJobId = handler.handle(job).save()

        assertNull(nextJobId)
        assertTrue(fetcher.requests.isEmpty())
        assertTrue(analyzer.requests.isEmpty())
        val saved = items.findById(item.id!!)!!
        assertEquals(ProcessStatus.PENDING, saved.processStatus)
        assertNull(saved.failCode)
        assertNull(saved.category)
    }

    @Test
    fun `카테고리가 없는 정리 실패 저장물의 다시 정리 작업을 철회로 건너뛰고 완료 전에 다시 동의했으면 처음 정리 작업을 넣는다`() {
        val item = items.put(
            savedItem(memberId = WITHDRAWN_MEMBER, processStatus = ProcessStatus.FAILED, category = null),
        )
        val job = jobFor(item, JobReason.RETRY)
        handler.onStart(job)
        val result = handler.handle(job)
        // 이어 가기(ItemService.resumePendingItems)는 정리 전 저장물만 보므로 이 저장물을 넣지 않는다.
        reagree(WITHDRAWN_MEMBER)
        completeJob(job)

        val nextJobId = result.save()

        val next = jobs.findById(nextJobId!!)!!
        assertEquals(item.id, next.savedItemId)
        assertEquals(JobType.ANALYZE, next.jobType)
        // 다시 정리 횟수(I-3)에 세지 않도록 이어 가기와 같은 처음 정리로 넣는다. 시작할 때 정리 중이 된다.
        assertEquals(JobReason.INITIAL, next.reason)
        assertEquals(ProcessStatus.FAILED, items.findById(item.id!!)!!.processStatus)
    }

    @Test
    fun `카테고리가 없는 정리 실패 저장물의 다시 정리 작업을 철회로 건너뛰면 정리 전으로 두어 다시 동의할 때 이어 가게 한다`() {
        val item = items.put(
            savedItem(memberId = WITHDRAWN_MEMBER, processStatus = ProcessStatus.FAILED, category = null),
        )
        val job = jobFor(item, JobReason.RETRY)
        handler.onStart(job)
        val result = handler.handle(job)
        completeJob(job)

        assertNull(result.save())
        assertEquals(ProcessStatus.PENDING, items.findById(item.id!!)!!.processStatus)
        assertEquals(listOf(job.id), jobs.all().map { it.id })
    }

    @Test
    fun `시작할 때는 철회였고 실행 전에 다시 동의했으면 실행할 때 정리 중으로 바꾼다`() {
        val item = pendingItem(memberId = WITHDRAWN_MEMBER)
        val job = jobFor(item)
        handler.onStart(job)
        // 이어 가기(ItemService.resumePendingItems)는 이 작업이 실행 중이라 작업을 넣지 못한다.
        reagree(WITHDRAWN_MEMBER)

        handler.handle(job).save()

        // 이어지는 벡터 작업이 정리 완료로 바꿀 수 있도록 정리 중이어야 한다.
        assertEquals(ProcessStatus.PROCESSING, items.findById(item.id!!)!!.processStatus)
    }

    @Test
    fun `정리 실패 저장물의 다시 정리가 시작할 때는 철회였고 실행 전에 다시 동의했으면 정리 중으로 바꾼다`() {
        // 카테고리가 없는 정리 실패 저장물은 다시 정리를 받아들일 때 정리 전으로 되돌아간다(I-3).
        val item = items.put(
            savedItem(
                memberId = WITHDRAWN_MEMBER,
                processStatus = ProcessStatus.PENDING,
                failCode = null,
                category = null,
            ),
        )
        val job = jobFor(item, JobReason.RETRY)
        handler.onStart(job)
        reagree(WITHDRAWN_MEMBER)

        handler.handle(job).save()

        val saved = items.findById(item.id!!)!!
        assertEquals(ProcessStatus.PROCESSING, saved.processStatus)
        assertNull(saved.failCode)
    }

    @Test
    fun `재분류 작업은 실행할 때도 화면 상태를 바꾸지 않는다`() {
        val item = items.put(savedItem(processStatus = ProcessStatus.DONE))

        handler.handle(jobFor(item, JobReason.CATEGORY_CHANGED)).save()

        assertEquals(ProcessStatus.DONE, items.findById(item.id!!)!!.processStatus)
    }

    @Test
    fun `정리 중으로 바꾼 뒤 철회했으면 건너뛸 때 정리 전으로 되돌린다`() {
        val item = pendingItem(memberId = WITHDRAWN_MEMBER)
        items.updateProcessStatus(item.id!!, ProcessStatus.PROCESSING, null, clock.instant())
        val job = jobFor(item)
        val result = handler.handle(job)
        completeJob(job)

        assertNull(result.save())
        val saved = items.findById(item.id)!!
        assertEquals(ProcessStatus.PENDING, saved.processStatus)
        assertNull(saved.failCode)
    }

    @Test
    fun `철회 상태면 재분류 작업은 결과 없이 다시 시도하지 않는 실패로 끝나고 화면 상태를 바꾸지 않는다`() {
        val item = items.put(
            savedItem(memberId = WITHDRAWN_MEMBER, processStatus = ProcessStatus.DONE, category = null),
        )
        val job = jobFor(item, JobReason.CATEGORY_CHANGED)

        val failure = assertThrows<JobFailure> { handler.handle(job) }
        handler.onFailed(job, failure)

        assertEquals(ItemJobError.RECLASSIFY_WITHDRAWN.name, failure.errorCode)
        assertFalse(failure.retryable)
        assertTrue(fetcher.requests.isEmpty())
        assertEquals(ProcessStatus.DONE, items.findById(item.id!!)!!.processStatus)
        assertEquals(1, jobs.all().size)
    }

    @Test
    fun `재분류를 요청한 뒤 철회했다가 다시 동의했어도 재분류 작업은 결과 없이 끝난다`() {
        val item = items.put(savedItem(processStatus = ProcessStatus.DONE, category = null, memo = "메모"))
        val job = jobFor(item, JobReason.CATEGORY_CHANGED)
        clock.advance(Duration.ofSeconds(10))
        withdraw(MEMBER)
        clock.advance(Duration.ofSeconds(10))
        reagree(MEMBER)

        val failure = assertThrows<JobFailure> { handler.handle(job) }

        assertEquals(ItemJobError.RECLASSIFY_WITHDRAWN.name, failure.errorCode)
        assertTrue(fetcher.requests.isEmpty())
    }

    @Test
    fun `재분류 분석 중에 철회하면 결과를 저장하지 않고 결과 없이 끝난다`() {
        val item = items.put(savedItem(processStatus = ProcessStatus.DONE, category = null, memo = "메모"))
        val job = jobFor(item, JobReason.CATEGORY_CHANGED)
        val result = handler.handle(job)
        withdraw(MEMBER)

        val failure = assertThrows<JobFailure> { result.save() }

        assertEquals(ItemJobError.RECLASSIFY_WITHDRAWN.name, failure.errorCode)
        assertNull(items.findById(item.id!!)!!.category)
    }

    @Test
    fun `철회한 뒤 5분이 지나 실행된 재분류 작업은 시간 초과가 아니라 결과 없이 끝난다`() {
        val item = items.put(
            savedItem(memberId = WITHDRAWN_MEMBER, processStatus = ProcessStatus.DONE, category = null),
        )
        val job = jobFor(item, JobReason.CATEGORY_CHANGED)
        clock.advance(Duration.ofMinutes(6))

        val failure = assertThrows<JobFailure> { handler.handle(job) }

        assertEquals(ItemJobError.RECLASSIFY_WITHDRAWN.name, failure.errorCode)
    }

    @Test
    fun `요청하고 5분이 지난 뒤 철회했으면 재분류 작업은 시간 초과로 끝난다`() {
        val item = items.put(savedItem(processStatus = ProcessStatus.DONE, category = null))
        val job = jobFor(item, JobReason.CATEGORY_CHANGED)
        clock.advance(Duration.ofMinutes(6))
        withdraw(MEMBER)

        val failure = assertThrows<JobFailure> { handler.handle(job) }

        assertEquals(ItemJobError.RECLASSIFY_TIME_LIMIT.name, failure.errorCode)
    }

    @Test
    fun `요청하고 5분이 지난 재분류 작업은 수집 · 분석 없이 다시 시도하지 않는 실패로 끝난다`() {
        val item = items.put(savedItem(processStatus = ProcessStatus.DONE, category = null))
        val job = jobFor(item, JobReason.CATEGORY_CHANGED)
        clock.advance(Duration.ofMinutes(5))

        val failure = assertThrows<JobFailure> { handler.handle(job) }

        assertEquals(ItemJobError.RECLASSIFY_TIME_LIMIT.name, failure.errorCode)
        assertFalse(failure.retryable)
        assertTrue(fetcher.requests.isEmpty())
    }

    @Test
    fun `저장하기 전에 요청하고 5분이 지났으면 재분류 결과를 버리고 다시 시도하지 않는 실패로 끝난다`() {
        val item = items.put(savedItem(processStatus = ProcessStatus.DONE, category = null, memo = "메모"))
        val job = jobFor(item, JobReason.CATEGORY_CHANGED)
        val result = handler.handle(job)
        clock.advance(Duration.ofMinutes(5))

        val failure = assertThrows<JobFailure> { result.save() }

        assertEquals(ItemJobError.RECLASSIFY_TIME_LIMIT.name, failure.errorCode)
        assertFalse(failure.retryable)
        assertNull(items.findById(item.id!!)!!.category)
    }

    @Test
    fun `요청하고 5분이 지나지 않은 재분류 작업은 분석한다`() {
        val item = items.put(savedItem(processStatus = ProcessStatus.DONE, category = null, memo = "메모"))
        val job = jobFor(item, JobReason.CATEGORY_CHANGED)
        clock.advance(Duration.ofMinutes(5).minusSeconds(1))

        handler.handle(job).save()

        assertEquals(analyzer.analysis.category, items.findById(item.id!!)!!.category)
    }

    @Test
    fun `철회 상태가 이어지면 건너뛴 작업은 정리 작업을 다시 넣지 않는다`() {
        val item = pendingItem(memberId = WITHDRAWN_MEMBER)
        val job = jobFor(item)
        val result = handler.handle(job)
        completeJob(job)

        assertNull(result.save())
        assertEquals(listOf(job.id), jobs.all().map { it.id })
    }

    @Test
    fun `분석 결과로 카테고리 · 요약 · 주제어를 저장한다`() {
        val item = pendingItem()

        handler.handle(jobFor(item)).save()

        val saved = items.findById(item.id!!)!!
        assertEquals(Category.PLACE, saved.category)
        assertEquals(CategorySource.AI, saved.categorySource)
        assertEquals("성수동 카페 소개", saved.summary)
        assertEquals(mapOf("place_name" to "카페 성수"), saved.categoryData)
        assertEquals("수집한 제목", saved.title)
        assertEquals(listOf("성수동", "카페"), items.findKeywords(item.id).map { it.keyword })
    }

    @Test
    fun `분석 결과를 저장하면서 임베딩 작업을 만들어 돌려준다`() {
        val item = pendingItem()

        val nextJobId = handler.handle(jobFor(item)).save()

        val embed = jobs.findById(nextJobId!!)!!
        assertEquals(JobType.EMBED, embed.jobType)
        assertEquals(item.id, embed.savedItemId)
        assertEquals(JobStatus.PENDING, embed.status)
    }

    @Test
    fun `분석기에는 수집한 내용과 메모를 준다`() {
        val item = pendingItem(memo = "주말에 가 볼 곳")

        handler.handle(jobFor(item))

        val request = analyzer.requests.single()
        assertEquals("본문", request.body)
        assertEquals("주말에 가 볼 곳", request.memo)
        assertEquals(item.memberId, request.memberId)
    }

    @Test
    fun `수집한 텍스트가 없으면 메모로만 분석하고 요약은 비운다`() {
        val item = pendingItem(memo = "친구가 추천한 맛집")
        fetcher.result =
            { fetchedLink(it, title = null, description = null, body = null, miss = FetchMiss.NOT_REQUESTED) }

        handler.handle(jobFor(item)).save()

        val request = analyzer.requests.single()
        assertNull(request.body)
        assertNull(request.title)
        assertEquals("친구가 추천한 맛집", request.memo)
        val saved = items.findById(item.id!!)!!
        assertEquals(Category.PLACE, saved.category)
        assertNull(saved.summary)
    }

    @Test
    fun `수집한 텍스트도 메모도 없으면 분석기를 부르지 않고 AI 가 고른 기타로 둔다`() {
        val item = pendingItem(memo = null)
        fetcher.result =
            { fetchedLink(it, title = null, description = null, body = null, miss = FetchMiss.NOT_REQUESTED) }

        handler.handle(jobFor(item)).save()

        assertTrue(analyzer.requests.isEmpty())
        val saved = items.findById(item.id!!)!!
        assertEquals(Category.ETC to CategorySource.AI, saved.category to saved.categorySource)
        assertNull(saved.categoryData)
        assertNull(saved.summary)
        assertTrue(items.findKeywords(item.id).isEmpty())
    }

    @Test
    fun `재분류는 분석 결과의 카테고리를 AI 출처로 채우고 처리 상태는 정리 완료 그대로 둔다`() {
        val item = items.put(savedItem(processStatus = ProcessStatus.DONE, category = null, memo = "친구 추천 맛집"))

        handler.handle(jobFor(item, JobReason.CATEGORY_CHANGED)).save()

        val saved = items.findById(item.id!!)!!
        assertEquals(Category.PLACE, saved.category)
        assertEquals(CategorySource.AI, saved.categorySource)
        assertEquals(ProcessStatus.DONE, saved.processStatus)
    }

    @Test
    fun `재분류 작업이 실행될 때 카테고리가 이미 정해졌으면 수집 · 분석 없이 아무것도 저장하지 않는다`() {
        val item = items.put(
            savedItem(
                processStatus = ProcessStatus.DONE,
                category = Category.SHOPPING,
                categorySource = CategorySource.USER,
                summary = "이전 요약",
            ),
        )

        val nextJobId = handler.handle(jobFor(item, JobReason.CATEGORY_CHANGED)).save()

        assertTrue(fetcher.requests.isEmpty())
        assertTrue(analyzer.requests.isEmpty())
        assertEquals(item, items.findById(item.id!!))
        assertNull(nextJobId)
    }

    @Test
    fun `재분류에서 분석기를 부르지 않으면 직접 고른 카테고리를 그대로 둔다`() {
        val item = items.put(
            savedItem(
                processStatus = ProcessStatus.DONE,
                memo = null,
                category = Category.SHOPPING,
                categorySource = CategorySource.USER,
            ),
        )
        fetcher.result =
            { fetchedLink(it, title = null, description = null, body = null, miss = FetchMiss.NOT_REQUESTED) }

        handler.handle(jobFor(item, JobReason.CATEGORY_CHANGED)).save()

        val saved = items.findById(item.id!!)!!
        assertEquals(Category.SHOPPING, saved.category)
        assertEquals(CategorySource.USER, saved.categorySource)
    }

    @Test
    fun `사용자가 고른 카테고리는 분석 결과로 덮지 않는다`() {
        val item = items.put(
            savedItem(
                processStatus = ProcessStatus.FAILED,
                category = Category.SHOPPING,
                categorySource = CategorySource.USER,
            ),
        )

        handler.handle(jobFor(item, JobReason.RETRY)).save()

        val saved = items.findById(item.id!!)!!
        assertEquals(Category.SHOPPING, saved.category)
        assertEquals(CategorySource.USER, saved.categorySource)
        assertEquals("성수동 카페 소개", saved.summary)
    }

    @Test
    fun `지워진 저장물이면 수집하지 않고 ITEM_DELETED 로 끝낸다`() {
        val item = items.put(savedItem(processStatus = ProcessStatus.PENDING, deletedAt = clock.instant()))

        val failure = assertThrows<JobFailure> { handler.handle(jobFor(item)) }

        assertEquals(ItemJobError.ITEM_DELETED.name, failure.errorCode)
        assertFalse(failure.retryable)
        assertTrue(fetcher.requests.isEmpty())
    }

    @Test
    fun `저장 전에 지워졌으면 ITEM_DELETED 로 끝낸다`() {
        val item = pendingItem()
        val result = handler.handle(jobFor(item))
        items.delete(item.id!!, clock.instant())

        val failure = assertThrows<JobFailure> { result.save() }

        assertEquals(ItemJobError.ITEM_DELETED.name, failure.errorCode)
        assertFalse(failure.retryable)
    }

    @Test
    fun `저장 전에 저장물이 바뀌었으면 다시 시도할 실패다`() {
        val item = pendingItem()
        val result = handler.handle(jobFor(item))
        items.saveAnalysisResult(item.id!!, item.version, analysisResultOf(item), clock.instant())

        val failure = assertThrows<JobFailure> { result.save() }

        assertEquals(ItemJobError.ITEM_VERSION_CONFLICT.name, failure.errorCode)
        assertTrue(failure.retryable)
    }

    @Test
    fun `비공개 · 없는 페이지 · 접근이 거절된 링크는 실패가 아니라 링크만 저장된 자료로 정리를 마친다`() {
        val cases: Map<String, () -> Unit> = mapOf(
            "비공개" to { fetcher.result = { fetchedLink(it, title = "주소의 제목 조각", miss = FetchMiss.BLOCKED) } },
            LinkError.LINK_NOT_FOUND.name to {
                fetcher.failWith = AppException(LinkError.LINK_NOT_FOUND, "status=404")
            },
            LinkError.LINK_BLOCKED.name to { fetcher.failWith = AppException(LinkError.LINK_BLOCKED, "status=403") },
        )

        cases.forEach { (case, deny) ->
            fetcher.failWith = null
            deny()
            val item = pendingItem()

            val nextJobId = handler.handle(jobFor(item)).save()

            val saved = items.findById(item.id!!)!!
            assertEquals(CollectLevel.LINK_MEMO, saved.collectLevel, case)
            assertEquals(Category.ETC to CategorySource.AI, saved.category to saved.categorySource, case)
            assertNull(saved.title, case)
            assertNull(saved.summary, case)
            assertEquals(item.platform, saved.platform, case)
            // 정리 완료는 이어지는 벡터 작업이 바꾼다.
            assertEquals(
                JobType.EMBED to JobReason.INITIAL,
                jobs.findById(nextJobId!!)!!.let {
                    it.jobType to it.reason
                },
            )
        }
        assertTrue(analyzer.requests.isEmpty())
    }

    @Test
    fun `접근할 수 없는 링크에 메모가 있으면 메모로만 분류한다`() {
        val item = pendingItem(memo = "친구가 추천한 맛집")
        fetcher.failWith = AppException(LinkError.LINK_NOT_FOUND)

        handler.handle(jobFor(item)).save()

        val request = analyzer.requests.single()
        assertEquals("친구가 추천한 맛집" to item.originalUrl, request.memo to request.url)
        assertNull(request.title)
        assertNull(request.body)
        val saved = items.findById(item.id!!)!!
        assertEquals(Category.PLACE to CategorySource.AI, saved.category to saved.categorySource)
        assertEquals(CollectLevel.LINK_MEMO, saved.collectLevel)
        assertNull(saved.summary)
    }

    @Test
    fun `요약까지 만든 뒤 실패한 저장물을 다시 정리할 때 원문에 접근할 수 없으면 전에 만든 요약과 주제어를 지킨다`() {
        val item = items.put(
            savedItem(
                processStatus = ProcessStatus.FAILED,
                failCode = ItemFailReason.TEMPORARY,
                category = Category.PLACE,
                title = "전에 받은 제목",
                summary = "전에 만든 요약",
                memo = null,
            ),
        )
        items.replaceKeywords(item.id!!, listOf("성수동"), clock.instant())
        fetcher.failWith = AppException(LinkError.LINK_NOT_FOUND)

        handler.handle(jobFor(item, JobReason.RETRY)).save()

        val saved = items.findById(item.id)!!
        assertEquals("전에 받은 제목" to "전에 만든 요약", saved.title to saved.summary)
        assertEquals(CollectLevel.AUTO, saved.collectLevel)
        assertEquals(Category.PLACE, saved.category)
        assertEquals(listOf("성수동"), items.findKeywords(item.id).map { it.keyword })
    }

    @Test
    fun `정리하다 멈췄던 저장물을 이어서 정리할 때 원문에 접근할 수 없으면 전에 고른 카테고리도 지킨다`() {
        // 카테고리와 요약을 저장한 뒤 벡터 단계에서 동의를 철회해 정리 전으로 돌아갔고, 다시 동의해 처음 정리가 다시 들어간 저장물이다.
        val item = items.put(
            savedItem(
                processStatus = ProcessStatus.PENDING,
                category = Category.SHOPPING,
                categorySource = CategorySource.AI,
                title = "전에 받은 제목",
                summary = "전에 만든 요약",
                memo = "나중에 보기",
            ).copy(categoryData = mapOf("brand" to "전에 고른 정보"), promptVersion = "before"),
        )
        fetcher.failWith = AppException(LinkError.LINK_BLOCKED)

        handler.handle(jobFor(item)).save()

        val saved = items.findById(item.id!!)!!
        assertEquals(Category.SHOPPING to CategorySource.AI, saved.category to saved.categorySource)
        assertEquals(item.categoryData, saved.categoryData)
        assertEquals(item.promptVersion, saved.promptVersion)
        assertEquals("전에 만든 요약", saved.summary)
    }

    @Test
    fun `전에 원문을 읽었으면 요약이 없어도 주제어와 수집 수준을 지킨다`() {
        val item = items.put(
            savedItem(
                processStatus = ProcessStatus.FAILED,
                failCode = ItemFailReason.TEMPORARY,
                category = Category.PLACE,
                title = "전에 받은 제목",
                summary = null,
                memo = null,
            ),
        )
        items.replaceKeywords(item.id!!, listOf("성수동"), clock.instant())
        fetcher.failWith = AppException(LinkError.LINK_NOT_FOUND)

        handler.handle(jobFor(item, JobReason.RETRY)).save()

        assertEquals(CollectLevel.AUTO, items.findById(item.id)!!.collectLevel)
        assertEquals(listOf("성수동"), items.findKeywords(item.id).map { it.keyword })
    }

    @Test
    fun `원문을 읽은 적 없이 메모로만 만든 주제어는 새 메모의 주제어로 바꾼다`() {
        val item = items.put(
            savedItem(
                processStatus = ProcessStatus.DONE,
                collectLevel = CollectLevel.LINK_MEMO,
                category = Category.ETC,
                categorySource = CategorySource.AI,
                title = null,
                summary = null,
                memo = "고친 메모",
            ),
        )
        items.replaceKeywords(item.id!!, listOf("옛 메모"), clock.instant())
        fetcher.failWith = AppException(LinkError.LINK_BLOCKED)

        handler.handle(jobFor(item, JobReason.CATEGORY_CHANGED)).save()

        val saved = items.findById(item.id)!!
        assertEquals(Category.PLACE to CollectLevel.LINK_MEMO, saved.category to saved.collectLevel)
        assertEquals(analyzer.analysis.keywords, items.findKeywords(item.id).map { it.keyword })
    }

    @Test
    fun `링크 연결 실패는 다시 시도할 실패다`() {
        val item = pendingItem()
        fetcher.failWith = AppException(LinkError.LINK_UNAVAILABLE)

        val failure = assertThrows<JobFailure> { handler.handle(jobFor(item)) }

        assertEquals(LinkError.LINK_UNAVAILABLE.name, failure.errorCode)
        assertTrue(failure.retryable)
    }

    @Test
    fun `링크 수집 실패는 수집기의 상세를 작업 실패 상세로 넘긴다`() {
        val item = pendingItem()
        fetcher.failWith = AppException(LinkError.LINK_UNAVAILABLE, "status=503")

        val failure = assertThrows<JobFailure> { handler.handle(jobFor(item)) }

        assertEquals("status=503", failure.message)
    }

    @Test
    fun `링크 수집이 누락되면 번호와 누락 사유를 INFO 로 남기고 주소는 남기지 않는다`(output: CapturedOutput) {
        val item = pendingItem(memo = "메모")
        val job = jobFor(item)
        fetcher.result = { fetchedLink(it, title = null, description = null, body = null, miss = FetchMiss.NOT_HTML) }

        handler.handle(job).save()

        val line = output.out.lines().single { "miss=" in it }
        assertTrue("INFO" in line, line)
        assertTrue(
            "링크 내용을 받지 못해 본문 없이 진행한다: jobId=${job.id}, savedItemId=${item.id}, miss=NOT_HTML" in line,
            line,
        )
        assertFalse(item.originalUrl!! in line, line)
    }

    @Test
    fun `접근할 수 없는 링크는 번호와 오류 코드 · 상세를 INFO 로 남기고 주소는 남기지 않는다`(output: CapturedOutput) {
        val item = pendingItem()
        val job = jobFor(item)
        fetcher.failWith = AppException(LinkError.LINK_BLOCKED, "status=403")

        handler.handle(job).save()

        val line = output.out.lines().single { "원문에 접근할 수 없어" in it }
        assertTrue("INFO" in line, line)
        assertTrue(
            "링크만 저장한다: jobId=${job.id}, savedItemId=${item.id}, cause=LINK_BLOCKED, detail=status=403" in line,
            line,
        )
        assertFalse(item.originalUrl!! in line, line)
    }

    @Test
    fun `사용량 상한에 걸리면 다시 시도하지 않는 실패다`() {
        val item = pendingItem()
        analyzer.failWith = AppException(LlmError.LLM_LIMIT_EXCEEDED)

        val failure = assertThrows<JobFailure> { handler.handle(jobFor(item)) }

        assertEquals(LlmError.LLM_LIMIT_EXCEEDED.name, failure.errorCode)
        assertFalse(failure.retryable)
    }

    @Test
    fun `LLM 연결 실패는 다시 시도할 실패다`() {
        val item = pendingItem()
        analyzer.failWith = AppException(LlmError.LLM_UNAVAILABLE)

        val failure = assertThrows<JobFailure> { handler.handle(jobFor(item)) }

        assertTrue(failure.retryable)
    }

    @Test
    fun `처음 정리가 실패로 끝나면 원인에 맞는 정리 실패가 된다`() {
        val cases = mapOf(
            LinkError.LINK_UNAVAILABLE.name to ItemFailReason.TEMPORARY,
            LlmError.LLM_LIMIT_EXCEEDED.name to ItemFailReason.DAILY_LIMIT,
            LlmError.LLM_UNAVAILABLE.name to ItemFailReason.TEMPORARY,
            "JOB_UNEXPECTED_ERROR" to ItemFailReason.TEMPORARY,
        )

        cases.forEach { (code, reason) ->
            val item = pendingItem()
            handler.onFailed(jobFor(item), jobFailure(code, retryable = false))

            val saved = items.findById(item.id!!)!!
            assertEquals(ProcessStatus.FAILED, saved.processStatus, code)
            assertEquals(reason, saved.failCode, code)
        }
    }

    @Test
    fun `재분류가 실패해도 화면 상태는 그대로다`() {
        val item = items.put(savedItem(processStatus = ProcessStatus.DONE))

        handler.onFailed(jobFor(item, JobReason.CATEGORY_CHANGED), jobFailure("LLM_UNAVAILABLE", retryable = false))

        assertEquals(ProcessStatus.DONE, items.findById(item.id!!)!!.processStatus)
    }

    @Test
    fun `재분류가 오류로 끝나면 카테고리를 AI 가 고른 기타로 두고 화면 상태는 그대로다`() {
        val item = items.put(savedItem(processStatus = ProcessStatus.DONE, category = null, memo = "메모"))

        handler.onFailed(jobFor(item, JobReason.CATEGORY_CHANGED), jobFailure("LLM_UNAVAILABLE", retryable = false))

        val saved = items.findById(item.id!!)!!
        assertEquals(Category.ETC, saved.category)
        assertEquals(CategorySource.AI, saved.categorySource)
        assertEquals(ProcessStatus.DONE, saved.processStatus)
    }

    @Test
    fun `자동 분류가 오류로 끝나 기타로 두면 실패 코드를 code 키로 남긴다`(output: CapturedOutput) {
        val item = items.put(savedItem(processStatus = ProcessStatus.DONE, category = null, memo = "메모"))
        val job = jobFor(item, JobReason.CATEGORY_CHANGED)

        handler.onFailed(job, jobFailure("LLM_UNAVAILABLE", retryable = false))

        val line = output.out.lines().single { "자동 분류가 오류로 끝나 기타로 둔다" in it }
        assertTrue("INFO" in line, line)
        assertTrue("jobId=${job.id}, savedItemId=${item.id}, code=LLM_UNAVAILABLE" in line, line)
    }

    @Test
    fun `재분류가 5분 제한으로 끝나도 카테고리를 기타로 둔다`() {
        val item = items.put(savedItem(processStatus = ProcessStatus.DONE, category = null, memo = "메모"))
        val job = jobFor(item, JobReason.CATEGORY_CHANGED)
        clock.advance(Duration.ofMinutes(5))

        val failure = assertThrows<JobFailure> { handler.handle(job) }
        handler.onFailed(job, failure)

        assertEquals(Category.ETC, items.findById(item.id!!)!!.category)
    }

    @Test
    fun `재분류 중에 카테고리를 직접 골랐으면 재분류가 오류로 끝나도 고른 값 그대로다`() {
        val item = items.put(
            savedItem(
                processStatus = ProcessStatus.DONE,
                category = Category.PLACE,
                categorySource = CategorySource.USER,
            ),
        )

        handler.onFailed(jobFor(item, JobReason.CATEGORY_CHANGED), jobFailure("LLM_UNAVAILABLE", retryable = false))

        val saved = items.findById(item.id!!)!!
        assertEquals(Category.PLACE, saved.category)
        assertEquals(CategorySource.USER, saved.categorySource)
    }

    @Test
    fun `동의 철회로 결과 없이 끝난 재분류는 카테고리를 기타로 두지 않는다`() {
        val item = items.put(
            savedItem(memberId = WITHDRAWN_MEMBER, processStatus = ProcessStatus.DONE, category = null),
        )
        val job = jobFor(item, JobReason.CATEGORY_CHANGED)

        val failure = assertThrows<JobFailure> { handler.handle(job) }
        handler.onFailed(job, failure)

        assertNull(items.findById(item.id!!)!!.category)
    }

    @Test
    fun `지운 저장물의 재분류가 끝나도 카테고리를 기타로 두지 않는다`() {
        val item = items.put(
            savedItem(processStatus = ProcessStatus.DONE, category = null, deletedAt = clock.instant()),
        )

        handler.onFailed(
            jobFor(item, JobReason.CATEGORY_CHANGED),
            JobFailure(ItemJobError.ITEM_DELETED),
        )

        assertNull(items.findById(item.id!!)!!.category)
    }

    @Test
    fun `처음 정리 · 다시 정리가 실패로 끝나면 카테고리가 없는 저장물을 AI 가 고른 기타로 둔다`() {
        listOf(JobReason.INITIAL, JobReason.RETRY).forEach { reason ->
            val item = pendingItem()

            handler.onFailed(jobFor(item, reason), jobFailure("LLM_UNAVAILABLE", retryable = false))

            val saved = items.findById(item.id!!)!!
            assertEquals(ProcessStatus.FAILED, saved.processStatus, reason.name)
            assertEquals(Category.ETC to CategorySource.AI, saved.category to saved.categorySource, reason.name)
        }
    }

    @Test
    fun `다시 정리가 실패로 끝나도 직접 고른 카테고리와 메모는 그대로다`() {
        val item = failedWithCategory(Category.PLACE, CategorySource.USER)

        handler.onFailed(jobFor(item, JobReason.RETRY), jobFailure("LLM_UNAVAILABLE", retryable = false))

        val saved = items.findById(item.id!!)!!
        assertEquals(Category.PLACE to CategorySource.USER, saved.category to saved.categorySource)
        assertEquals("메모", saved.memo)
    }

    @Test
    fun `메모 자동 분류는 링크를 다시 받지 않고 메모로만 카테고리를 골라 카테고리만 저장한다`() {
        val item = failedWithMemo()
        val job = jobFor(item, JobReason.MEMO_CLASSIFY)

        handler.handle(job).save()

        val saved = items.findById(item.id!!)!!
        assertTrue(fetcher.requests.isEmpty())
        assertEquals("주말에 갈 카페", analyzer.requests.single().memo)
        assertNull(analyzer.requests.single().body)
        assertEquals(Category.PLACE, saved.category)
        assertEquals(CategorySource.AI, saved.categorySource)
        assertEquals(item.title, saved.title)
        assertEquals(item.summary, saved.summary)
        assertEquals(ProcessStatus.FAILED, saved.processStatus)
        assertEquals(ItemFailReason.ACCESS_DENIED, saved.failCode)
        assertTrue(items.findKeywords(item.id).isEmpty())
    }

    @Test
    fun `메모 자동 분류가 사용량 상한에 걸리면 다시 시도하지 않고 연결 실패면 다시 시도한다`() {
        val cases = mapOf(
            LlmError.LLM_LIMIT_EXCEEDED to false,
            LlmError.LLM_RATE_LIMITED to true,
            LlmError.LLM_UNAVAILABLE to true,
        )

        cases.forEach { (code, retryable) ->
            analyzer.failWith = AppException(code)

            val failure = assertThrows<JobFailure> {
                handler.handle(jobFor(failedWithMemo(), JobReason.MEMO_CLASSIFY))
            }

            assertEquals(code.name, failure.errorCode)
            assertEquals(retryable, failure.retryable, code.name)
        }
    }

    @Test
    fun `메모 자동 분류 중에 저장물이 바뀌면 결과를 버리고 다시 시도할 실패다`() {
        val item = failedWithMemo()
        val result = handler.handle(jobFor(item, JobReason.MEMO_CLASSIFY))
        items.updateMemo(item.id!!, "고친 메모", clock.instant())

        val failure = assertThrows<JobFailure> { result.save() }

        assertEquals(ItemJobError.ITEM_VERSION_CONFLICT.name, failure.errorCode)
        assertTrue(failure.retryable)
        assertNull(items.findById(item.id)!!.category)
    }

    @Test
    fun `메모 자동 분류 중에 지워진 저장물은 다시 시도하지 않는 실패다`() {
        val item = failedWithMemo()
        val result = handler.handle(jobFor(item, JobReason.MEMO_CLASSIFY))
        items.delete(item.id!!, clock.instant())

        val failure = assertThrows<JobFailure> { result.save() }

        assertEquals(ItemJobError.ITEM_DELETED.name, failure.errorCode)
        assertFalse(failure.retryable)
    }

    @Test
    fun `링크 수집 오류는 접근할 수 없는 링크를 빼고 모두 다시 시도할 실패다`() {
        val denied = setOf(LinkError.LINK_NOT_FOUND, LinkError.LINK_BLOCKED)

        (LinkError.entries - denied).forEach { code ->
            fetcher.failWith = AppException(code)

            val failure = assertThrows<JobFailure> { handler.handle(jobFor(pendingItem())) }

            assertEquals(code.name, failure.errorCode)
            assertTrue(failure.retryable, code.name)
        }
    }

    @Test
    fun `분석 중 LLM 오류가 아닌 예외는 그대로 던진다`() {
        analyzer.failWith = AppException(ItemError.ITEM_NOT_FOUND)

        val error = assertThrows<AppException> { handler.handle(jobFor(pendingItem(memo = "메모"))) }

        assertEquals(ItemError.ITEM_NOT_FOUND, error.errorCode)
    }

    @Test
    fun `메모 자동 분류 중 LLM 오류가 아닌 예외는 그대로 던진다`() {
        analyzer.failWith = AppException(ItemError.ITEM_NOT_FOUND)

        val error = assertThrows<AppException> { handler.handle(jobFor(failedWithMemo(), JobReason.MEMO_CLASSIFY)) }

        assertEquals(ItemError.ITEM_NOT_FOUND, error.errorCode)
    }

    @Test
    fun `링크 수집 중 링크 오류가 아닌 예외는 그대로 던진다`() {
        fetcher.failWith = AppException(ItemError.ITEM_NOT_FOUND)

        val error = assertThrows<AppException> { handler.handle(jobFor(pendingItem())) }

        assertEquals(ItemError.ITEM_NOT_FOUND, error.errorCode)
    }

    @Test
    fun `메모 자동 분류 중에 카테고리를 직접 고르면 결과를 버린다`() {
        val item = failedWithMemo()
        val job = jobFor(item, JobReason.MEMO_CLASSIFY)
        items.changeCategory(item.id!!, Category.SHOPPING, clock.instant())

        handler.handle(job).save()

        assertEquals(Category.SHOPPING, items.findById(item.id)!!.category)
        assertTrue(analyzer.requests.isEmpty())
    }

    @Test
    fun `메모를 써서 시작한 분류도 링크를 다시 받지 않고 메모로만 분류한다`() {
        val item = failedWithMemo()
        val job = jobFor(item, JobReason.MEMO_WRITTEN)

        val nextJobId = handler.handle(job).save()

        assertTrue(fetcher.requests.isEmpty())
        assertEquals("주말에 갈 카페", analyzer.requests.single().memo)
        assertEquals(Category.PLACE, items.findById(item.id!!)!!.category)
        assertNull(nextJobId)
    }

    @Test
    fun `메모를 써서 시작한 분류는 그사이 메모를 지우면 분석하지 않고 결과 없이 실패로 끝나고 카테고리를 그대로 둔다`() {
        val item = failedWithMemo()
        val job = jobFor(item, JobReason.MEMO_WRITTEN)
        items.updateMemo(item.id!!, null, clock.instant())

        val failure = assertThrows<JobFailure> { handler.handle(job) }
        handler.onFailed(job, failure)

        assertEquals(ItemJobError.MEMO_CLASSIFY_NO_RESULT.name, failure.errorCode)
        assertTrue(fetcher.requests.isEmpty() && analyzer.requests.isEmpty())
        assertNull(items.findById(item.id)!!.category)
    }

    @Test
    fun `메모를 써서 시작한 분류에 AI 가 답하는 동안 메모를 지우거나 직접 고르면 결과를 저장하지 않고 다시 실행할 때 결과 없이 끝난다`() {
        val changes = mapOf<String, (Long) -> Unit>(
            "메모 지움" to { items.updateMemo(it, null, clock.instant()) },
            "직접 고름" to { items.changeCategory(it, Category.ETC, clock.instant()) },
        )

        changes.forEach { (name, change) ->
            val item = failedWithMemo()
            val job = jobFor(item, JobReason.MEMO_WRITTEN)
            val result = handler.handle(job)
            change(item.id!!)
            val changed = items.findById(item.id)

            assertEquals(
                ItemJobError.ITEM_VERSION_CONFLICT.name,
                assertThrows<JobFailure>(name) { result.save() }.errorCode,
                name,
            )
            assertEquals(
                ItemJobError.MEMO_CLASSIFY_NO_RESULT.name,
                assertThrows<JobFailure>(name) { handler.handle(job) }.errorCode,
                name,
            )
            assertEquals(changed, items.findById(item.id), name)
        }
    }

    @Test
    fun `메모 자동 분류가 실행될 때 메모가 지워졌으면 분석하지 않고 미분류로 끝난다`() {
        val item = failedWithMemo()
        val job = jobFor(item, JobReason.MEMO_CLASSIFY)
        items.updateMemo(item.id!!, null, clock.instant())

        handler.handle(job).save()

        assertNull(items.findById(item.id)!!.category)
        assertTrue(analyzer.requests.isEmpty())
    }

    @Test
    fun `메모 자동 분류를 시작하고 5분이 지나면 시간 초과로 끝나고 카테고리를 기타로 둔다`() {
        val item = failedWithMemo()
        val job = startedJobFor(item, JobReason.MEMO_CLASSIFY)
        clock.advance(Duration.ofMinutes(5))

        val failure = assertThrows<JobFailure> { handler.handle(job) }
        handler.onFailed(job, failure)

        assertEquals(ItemJobError.RECLASSIFY_TIME_LIMIT.name, failure.errorCode)
        assertEquals(Category.ETC, items.findById(item.id!!)!!.category)
        assertEquals(ProcessStatus.FAILED, items.findById(item.id)!!.processStatus)
    }

    @Test
    fun `메모 자동 분류가 차례를 기다린 시간은 5분에 넣지 않는다`() {
        val item = failedWithMemo()
        val waiting = jobFor(item, JobReason.MEMO_CLASSIFY)
        clock.advance(Duration.ofMinutes(59))
        jobs.start(waiting.id!!, clock.instant(), clock.instant())

        handler.handle(jobs.findById(waiting.id)!!).save()

        assertEquals(analyzer.analysis.category, items.findById(item.id!!)!!.category)
    }

    @Test
    fun `메모 자동 분류가 오류로 끝나도 처리 상태와 실패 원인은 그대로다`() {
        val item = failedWithMemo()

        handler.onFailed(jobFor(item, JobReason.MEMO_CLASSIFY), jobFailure("LLM_UNAVAILABLE", retryable = false))

        val saved = items.findById(item.id!!)!!
        assertEquals(Category.ETC, saved.category)
        assertEquals(ProcessStatus.FAILED, saved.processStatus)
        assertEquals(ItemFailReason.ACCESS_DENIED, saved.failCode)
    }

    @Test
    fun `새 메모로 대신한 메모 자동 분류 작업은 기타로 두지 않는다`() {
        val item = failedWithMemo()

        handler.onFailed(
            jobFor(item, JobReason.MEMO_CLASSIFY),
            JobFailure(ItemJobError.MEMO_CLASSIFY_SUPERSEDED),
        )

        assertNull(items.findById(item.id!!)!!.category)
    }

    @Test
    fun `AI 가 고른 카테고리가 있는 정리 실패 저장물도 메모 자동 분류가 오류로 끝나면 기타로 둔다`() {
        val item = items.put(
            savedItem(
                processStatus = ProcessStatus.FAILED,
                failCode = ItemFailReason.ACCESS_DENIED,
                category = Category.PLACE,
                categorySource = CategorySource.AI,
                memo = "고친 메모",
            ),
        )

        handler.onFailed(jobFor(item, JobReason.MEMO_CLASSIFY), jobFailure("LLM_UNAVAILABLE", retryable = false))

        assertEquals(Category.ETC, items.findById(item.id!!)!!.category)
    }

    @Test
    fun `메모를 지운 뒤 5분이 지나 실행된 메모 자동 분류는 시간 초과가 아니라 미분류로 끝난다`() {
        val item = failedWithMemo()
        val job = jobFor(item, JobReason.MEMO_CLASSIFY)
        items.updateMemo(item.id!!, null, clock.instant())
        clock.advance(Duration.ofMinutes(6))

        handler.handle(job).save()

        assertNull(items.findById(item.id)!!.category)
    }

    @Test
    fun `메모를 지운 저장물의 메모 자동 분류가 실패로 끝나도 기타로 두지 않는다`() {
        listOf(JobReason.MEMO_CLASSIFY, JobReason.MEMO_WRITTEN).forEach { reason ->
            val item = failedWithMemo()
            items.updateMemo(item.id!!, null, clock.instant())

            handler.onFailed(jobFor(item, reason), JobFailure(ItemJobError.ITEM_VERSION_CONFLICT))

            assertNull(items.findById(item.id)!!.category, "$reason")
        }
    }

    @Test
    fun `자동 분류 중에 동의를 철회한 뒤 다른 오류로 실패하면 기타로 두지 않는다`() {
        val item = items.put(savedItem(processStatus = ProcessStatus.DONE, category = null, memo = "메모"))
        val job = jobFor(item, JobReason.CATEGORY_CHANGED)
        clock.advance(Duration.ofMinutes(1))
        withdraw(MEMBER)
        clock.advance(Duration.ofSeconds(30))

        handler.onFailed(job, jobFailure("LLM_UNAVAILABLE", retryable = false))

        assertNull(items.findById(item.id!!)!!.category)
    }

    @Test
    fun `더 나중에 만든 정리 작업이 있으면 앞 자동 분류 작업의 실패는 기타로 두지 않는다`() {
        val item = failedWithMemo()
        val old = jobFor(item, JobReason.MEMO_CLASSIFY)
        jobs.failUnfinished(old.id!!, "LLM_UNAVAILABLE", null, clock.instant())
        clock.advance(Duration.ofSeconds(10))
        jobFor(item, JobReason.MEMO_CLASSIFY)

        handler.onFailed(old, jobFailure("LLM_UNAVAILABLE", retryable = false))

        assertNull(items.findById(item.id!!)!!.category)
    }

    @Test
    fun `카테고리가 있는 정리 실패 저장물의 다시 정리는 시작해도 정리 중으로 바꾸지 않는다`() {
        val item = failedWithCategory()
        val job = jobFor(item, JobReason.RETRY)

        handler.onStart(job)
        handler.handle(job).save()

        val saved = items.findById(item.id!!)!!
        assertEquals(ProcessStatus.FAILED, saved.processStatus)
        assertEquals(ItemFailReason.TEMPORARY, saved.failCode)
    }

    @Test
    fun `기타가 아닌 카테고리가 있는 정리 실패 저장물의 다시 정리는 원문 결과를 저장하고 카테고리는 그대로 둔다`() {
        val item = failedWithCategory(Category.SHOPPING)

        val nextJobId = handler.handle(jobFor(item, JobReason.RETRY)).save()

        val saved = items.findById(item.id!!)!!
        assertEquals(Category.SHOPPING, saved.category)
        assertEquals(CategorySource.AI, saved.categorySource)
        assertNull(saved.categoryData)
        assertEquals("성수동 카페 소개", saved.summary)
        assertEquals("수집한 제목", saved.title)
        assertEquals(listOf("성수동", "카페"), items.findKeywords(item.id).map { it.keyword })
        val embed = jobs.findById(nextJobId!!)!!
        assertEquals(Pair(JobType.EMBED, JobReason.RETRY), Pair(embed.jobType, embed.reason))
    }

    @Test
    fun `AI 가 고른 기타인 정리 실패 저장물의 다시 정리는 새로 찾은 카테고리로 바꾼다`() {
        val item = failedWithCategory(Category.ETC)

        handler.handle(jobFor(item, JobReason.RETRY)).save()

        val saved = items.findById(item.id!!)!!
        assertEquals(Category.PLACE to CategorySource.AI, saved.category to saved.categorySource)
        assertEquals(ProcessStatus.FAILED, saved.processStatus)
    }

    @Test
    fun `직접 고른 기타인 정리 실패 저장물의 다시 정리는 카테고리를 바꾸지 않는다`() {
        val item = failedWithCategory(Category.ETC, CategorySource.USER)

        handler.handle(jobFor(item, JobReason.RETRY)).save()

        val saved = items.findById(item.id!!)!!
        assertEquals(Category.ETC to CategorySource.USER, saved.category to saved.categorySource)
    }

    @Test
    fun `AI 가 고른 기타인 정리 실패 저장물의 다시 정리에 분류할 내용이 없으면 기타로 남는다`() {
        val item = failedWithCategory(Category.ETC, memo = null)
        fetcher.result = { fetchedLink(it, title = null, description = null, body = null, miss = FetchMiss.NOT_HTML) }

        handler.handle(jobFor(item, JobReason.RETRY)).save()

        assertTrue(analyzer.requests.isEmpty())
        val saved = items.findById(item.id!!)!!
        assertEquals(Category.ETC to CategorySource.AI, saved.category to saved.categorySource)
    }

    @Test
    fun `카테고리가 있는 정리 실패 저장물의 다시 정리가 실패하면 정리 실패 그대로 실패 원인만 바꾼다`() {
        val item = failedWithCategory()

        handler.onFailed(jobFor(item, JobReason.RETRY), jobFailure(LlmError.LLM_LIMIT_EXCEEDED.name, retryable = false))

        val saved = items.findById(item.id!!)!!
        assertEquals(ProcessStatus.FAILED, saved.processStatus)
        assertEquals(ItemFailReason.DAILY_LIMIT, saved.failCode)
        assertEquals(Category.PLACE, saved.category)
    }

    @Test
    fun `메모가 있는 저장물의 처음 정리가 실패로 끝나면 메모 자동 분류와 메모 벡터 작업을 만들어 돌려준다`() {
        val item = pendingItem(memo = "나트랑 숙소")

        val nextJobIds = handler.onFailed(
            failedJobFor(item),
            jobFailure(LinkError.LINK_UNAVAILABLE.name, retryable = false),
        )

        val created = nextJobIds.map { jobs.findById(it)!! }
        assertEquals(
            listOf(JobType.ANALYZE to JobReason.MEMO_CLASSIFY, JobType.EMBED to JobReason.MEMO_CHANGED),
            created.map { it.jobType to it.reason },
        )
        assertTrue(created.all { it.savedItemId == item.id && it.status == JobStatus.PENDING })
        val saved = items.findById(item.id!!)!!
        assertEquals(ProcessStatus.FAILED, saved.processStatus)
        assertEquals(ItemFailReason.TEMPORARY, saved.failCode)
    }

    @Test
    fun `메모 자동 분류 작업을 만든 뒤에 정리 실패로 바꾼다`() {
        val item = pendingItem(memo = "나트랑 숙소")
        var latestWhenFailed: ProcessingJob? = null
        items.beforeUpdateProcessStatus = { id, status ->
            if (status == ProcessStatus.FAILED) latestWhenFailed = jobs.findLatestAnalyze(id)
        }

        handler.onFailed(failedJobFor(item), jobFailure(LinkError.LINK_UNAVAILABLE.name, retryable = false))

        assertEquals(JobReason.MEMO_CLASSIFY, latestWhenFailed?.reason)
    }

    @Test
    fun `실패 원인과 상관없이 메모 자동 분류를 시작한다`() {
        val codes =
            listOf(LinkError.LINK_UNAVAILABLE.name, LlmError.LLM_LIMIT_EXCEEDED.name, LlmError.LLM_UNAVAILABLE.name)

        codes.forEach { code ->
            val item = pendingItem(memo = "나트랑 숙소")

            val nextJobIds = handler.onFailed(failedJobFor(item), jobFailure(code, retryable = false))

            assertEquals(2, nextJobIds.size, code)
        }
    }

    @Test
    fun `카테고리가 없는 저장물의 다시 정리가 실패로 끝나도 메모 자동 분류를 시작한다`() {
        val item = pendingItem(memo = "나트랑 숙소")

        val nextJobIds = handler.onFailed(
            failedJobFor(item, JobReason.RETRY),
            jobFailure("LINK_UNAVAILABLE", retryable = false),
        )

        assertEquals(JobReason.MEMO_CLASSIFY, jobs.findById(nextJobIds.first())!!.reason)
    }

    @Test
    fun `메모와 함께 담은 이미지의 처음 정리가 실패로 끝나도 기타로 두고 메모 자동 분류를 시작한다`() {
        val item = items.put(imageItem(memo = "나트랑 숙소"))

        val nextJobIds = handler.onFailed(failedJobFor(item), jobFailure("LLM_UNAVAILABLE", retryable = false))

        val saved = items.findById(item.id!!)!!
        assertEquals(ProcessStatus.FAILED to Category.ETC, saved.processStatus to saved.category)
        assertEquals(
            listOf(JobReason.MEMO_CLASSIFY, JobReason.MEMO_CHANGED),
            nextJobIds.map { jobs.findById(it)!!.reason },
        )
    }

    @Test
    fun `AI 가 고른 기타인 정리 실패 저장물의 다시 정리가 실패로 끝나도 메모 자동 분류를 시작한다`() {
        val item = failedWithCategory(Category.ETC)

        val nextJobIds = handler.onFailed(
            failedJobFor(item, JobReason.RETRY),
            jobFailure("LINK_UNAVAILABLE", retryable = false),
        )

        assertEquals(
            listOf(JobReason.MEMO_CLASSIFY, JobReason.MEMO_CHANGED),
            nextJobIds.map { jobs.findById(it)!!.reason },
        )
    }

    @Test
    fun `메모가 없거나 기타가 아닌 카테고리가 있거나 직접 골랐으면 정리 실패로만 바꾸고 작업을 만들지 않는다`() {
        val noMemo = pendingItem()
        val withCategory = failedWithCategory(Category.PLACE)
        val chosen = items.put(
            savedItem(
                processStatus = ProcessStatus.FAILED,
                failCode = ItemFailReason.TEMPORARY,
                category = Category.ETC,
                categorySource = CategorySource.USER,
                memo = "나트랑 숙소",
            ),
        )
        val cases = listOf(
            failedJobFor(noMemo),
            failedJobFor(withCategory, JobReason.RETRY),
            failedJobFor(chosen, JobReason.RETRY),
        )
        val before = jobs.all().size

        val nextJobIds = cases.flatMap { handler.onFailed(it, jobFailure("LINK_UNAVAILABLE", retryable = false)) }

        assertTrue(nextJobIds.isEmpty())
        assertEquals(before, jobs.all().size)
        val statuses = listOf(noMemo, withCategory, chosen).map { items.findById(it.id!!)!!.processStatus }
        assertEquals(List(3) { ProcessStatus.FAILED }, statuses)
    }

    @Test
    fun `메모 벡터 작업을 만들다 실패해도 먼저 만든 메모 자동 분류 작업은 돌려주고 정리 실패로 바꾼다`() {
        val item = pendingItem(memo = "나트랑 숙소")
        val job = failedJobFor(item)
        jobs.createFailureFor = { if (it.jobType == JobType.EMBED) IllegalStateException("DB 장애") else null }

        val nextJobIds = handler.onFailed(job, jobFailure(LinkError.LINK_UNAVAILABLE.name, retryable = false))

        assertEquals(listOf(JobReason.MEMO_CLASSIFY), nextJobIds.map { jobs.findById(it)!!.reason })
        assertEquals(ProcessStatus.FAILED, items.findById(item.id!!)!!.processStatus)
    }

    @Test
    fun `메모 자동 분류 작업을 만들다 실패해도 메모 벡터 작업은 만들어 돌려주고 정리 실패로 바꾼다`() {
        val item = pendingItem(memo = "나트랑 숙소")
        val job = failedJobFor(item)
        jobs.createFailureFor = { if (it.jobType == JobType.ANALYZE) IllegalStateException("DB 장애") else null }

        val nextJobIds = handler.onFailed(job, jobFailure(LinkError.LINK_UNAVAILABLE.name, retryable = false))

        assertEquals(listOf(JobReason.MEMO_CHANGED), nextJobIds.map { jobs.findById(it)!!.reason })
        assertEquals(ProcessStatus.FAILED, items.findById(item.id!!)!!.processStatus)
    }

    @Test
    fun `지워진 저장물의 정리 실패는 메모 자동 분류를 시작하지 않는다`() {
        val item = pendingItem(memo = "나트랑 숙소")

        val nextJobIds =
            handler.onFailed(failedJobFor(item), JobFailure(ItemJobError.ITEM_DELETED))

        assertTrue(nextJobIds.isEmpty())
    }

    @Test
    fun `카테고리가 있는 정리 실패 저장물의 다시 정리를 요청한 뒤 철회했으면 수집 · 분석 없이 결과 없이 끝난다`() {
        val item = failedWithCategory()
        val job = jobFor(item, JobReason.RETRY)
        clock.advance(Duration.ofSeconds(1))
        withdraw(MEMBER)

        handler.onStart(job)
        val failure = assertThrows<JobFailure> { handler.handle(job) }
        handler.onFailed(job, failure)

        assertEquals(ItemJobError.RETRY_WITHDRAWN.name, failure.errorCode)
        assertFalse(failure.retryable)
        assertTrue(fetcher.requests.isEmpty())
        val saved = items.findById(item.id!!)!!
        assertEquals(ProcessStatus.FAILED, saved.processStatus)
        assertEquals(ItemFailReason.TEMPORARY, saved.failCode)
    }

    @Test
    fun `카테고리가 있는 정리 실패 저장물의 다시 정리는 철회했다가 다시 동의해도 이어 가지 않는다`() {
        val item = failedWithCategory()
        val job = jobFor(item, JobReason.RETRY)
        clock.advance(Duration.ofSeconds(1))
        withdraw(MEMBER)
        clock.advance(Duration.ofSeconds(1))
        reagree(MEMBER)

        val failure = assertThrows<JobFailure> { handler.handle(job) }

        assertEquals(ItemJobError.RETRY_WITHDRAWN.name, failure.errorCode)
        assertEquals(listOf(job.id), jobs.all().map { it.id })
    }

    @Test
    fun `카테고리가 있는 정리 실패 저장물의 다시 정리 분석 중에 철회하면 결과를 저장하지 않는다`() {
        val item = failedWithCategory()
        val result = handler.handle(jobFor(item, JobReason.RETRY))
        clock.advance(Duration.ofSeconds(1))
        withdraw(MEMBER)

        val failure = assertThrows<JobFailure> { result.save() }

        assertEquals(ItemJobError.RETRY_WITHDRAWN.name, failure.errorCode)
        assertNull(items.findById(item.id!!)!!.summary)
    }

    @Test
    fun `벡터 만들기만 실패한 저장물을 다시 정리하면 수집 · 분석 없이 벡터 작업만 만든다`() {
        val item = failedWithCategory()
        completeJob(jobFor(item))
        val job = jobFor(item, JobReason.RETRY)

        handler.onStart(job)
        val next = handler.handle(job).save()

        assertTrue(fetcher.requests.isEmpty() && analyzer.requests.isEmpty())
        val embed = jobs.findById(next!!)!!
        assertEquals(JobType.EMBED to JobReason.RETRY, embed.jobType to embed.reason)
        assertEquals(item, items.findById(item.id!!))
    }

    @Test
    fun `AI 가 고른 기타는 벡터 만들기만 실패했어도 처음부터 다시 정리해 새 카테고리로 바꾼다`() {
        val item = failedWithCategory(Category.ETC, CategorySource.AI)
        completeJob(jobFor(item))

        handler.handle(jobFor(item, JobReason.RETRY)).save()

        assertEquals(1, fetcher.requests.size)
        assertEquals(1, analyzer.requests.size)
        val saved = items.findById(item.id!!)!!
        assertTrue(saved.category != Category.ETC && saved.categorySource == CategorySource.AI)
    }

    @Test
    fun `직접 고른 기타는 벡터 만들기만 실패했으면 벡터만 다시 만든다`() {
        val item = failedWithCategory(Category.ETC, CategorySource.USER)
        completeJob(jobFor(item))

        val next = handler.handle(jobFor(item, JobReason.RETRY)).save()

        assertTrue(fetcher.requests.isEmpty() && analyzer.requests.isEmpty())
        assertEquals(JobType.EMBED, jobs.findById(next!!)!!.jobType)
        assertEquals(item, items.findById(item.id!!))
    }

    @Test
    fun `벡터만 다시 만든 다시 정리가 또 벡터에서 실패해도 다음 다시 정리는 벡터만 만든다`() {
        val item = failedWithCategory()
        completeJob(jobFor(item))
        completeJob(jobFor(item, JobReason.RETRY))

        handler.handle(jobFor(item, JobReason.RETRY)).save()

        assertTrue(fetcher.requests.isEmpty() && analyzer.requests.isEmpty())
    }

    @Test
    fun `정리에 성공한 뒤의 메모 자동 분류는 벡터만 다시 만들지 정할 때 보지 않는다`() {
        val item = failedWithCategory()
        completeJob(jobFor(item))
        failedJobFor(item, JobReason.MEMO_CLASSIFY)

        handler.handle(jobFor(item, JobReason.RETRY)).save()

        assertTrue(fetcher.requests.isEmpty() && analyzer.requests.isEmpty())
    }

    @Test
    fun `앞의 정리가 수집 · 분석에서 실패했으면 메모로 분류했어도 처음부터 다시 정리한다`() {
        val item = failedWithCategory()
        failedJobFor(item)
        completeJob(jobFor(item, JobReason.MEMO_CLASSIFY))

        handler.handle(jobFor(item, JobReason.RETRY)).save()

        assertEquals(1, fetcher.requests.size)
        assertEquals(1, analyzer.requests.size)
    }

    @Test
    fun `벡터만 다시 만드는 다시 정리도 끝내기 전에 철회하면 벡터 작업을 만들지 않는다`() {
        val item = failedWithCategory()
        completeJob(jobFor(item))
        val result = handler.handle(jobFor(item, JobReason.RETRY))
        clock.advance(Duration.ofSeconds(1))
        withdraw(MEMBER)

        val failure = assertThrows<JobFailure> { result.save() }

        assertEquals(ItemJobError.RETRY_WITHDRAWN.name, failure.errorCode)
        assertTrue(jobs.all().none { it.jobType == JobType.EMBED })
    }

    /** 카테고리가 있는 정리 실패 저장물. 기본은 AI 가 고른 맛집 · 장소이고, 컬렉션에 들어가 있다. */
    private fun failedWithCategory(
        category: Category = Category.PLACE,
        source: CategorySource = CategorySource.AI,
        memo: String? = "메모",
    ): SavedItem = items.put(
        savedItem(
            processStatus = ProcessStatus.FAILED,
            failCode = ItemFailReason.TEMPORARY,
            category = category,
            categorySource = source,
            title = null,
            memo = memo,
        ),
    )

    private fun failedWithMemo(): SavedItem = items.put(
        savedItem(
            processStatus = ProcessStatus.FAILED,
            failCode = ItemFailReason.ACCESS_DENIED,
            category = null,
            memo = "주말에 갈 카페",
        ),
    )

    private fun pendingItem(memo: String? = null, memberId: Long = MEMBER): SavedItem = items.put(
        savedItem(
            memberId = memberId,
            processStatus = ProcessStatus.PENDING,
            category = null,
            title = null,
            ogImageUrl = null,
            memo = memo,
        ),
    )

    /** 워커가 실행을 잡은 작업. */
    private fun startedJobFor(item: SavedItem, reason: JobReason): ProcessingJob {
        val job = jobFor(item, reason)
        jobs.start(job.id!!, clock.instant(), clock.instant())
        return jobs.findById(job.id)!!
    }

    private fun jobFor(item: SavedItem, reason: JobReason = JobReason.INITIAL): ProcessingJob =
        jobs.create(ProcessingJob.create(item.id!!, JobType.ANALYZE, reason, clock.instant()))!!

    /** 서비스가 [AnalyzeJobHandler.onFailed] 를 부르기 전처럼 FAILED 로 끝낸 정리 작업. */
    private fun failedJobFor(item: SavedItem, reason: JobReason = JobReason.INITIAL): ProcessingJob {
        val job = jobFor(item, reason)
        val attempt = jobs.start(job.id!!, clock.instant(), clock.instant())!!
        jobs.fail(job.id, attempt, "LINK_UNAVAILABLE", null, clock.instant())
        return jobs.findById(job.id)!!
    }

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

    /** 작업 완료 트랜잭션([com.depromeet.checkout.core.job.JobCompletionService])이 결과를 저장하기 전에 DONE 으로 바꾸는 것을 흉내 낸다. */
    private fun completeJob(job: ProcessingJob) {
        val attempt = jobs.start(job.id!!, clock.instant(), clock.instant())!!
        jobs.complete(job.id, attempt, clock.instant())
    }

    private fun analysisResultOf(item: SavedItem) = AnalysisResult(
        title = item.title,
        ogImageUrl = item.ogImageUrl,
        platform = item.platform,
        collectLevel = item.collectLevel,
        category = Category.ETC,
        categorySource = CategorySource.AI,
        summary = null,
        categoryData = null,
        promptVersion = null,
    )

    companion object {
        /** 저장물 픽스처의 기본 회원. 모든 약관에 동의했다. */
        private const val MEMBER = 1L
        private const val WITHDRAWN_MEMBER = 2L
    }
}
