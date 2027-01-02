package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.image.FakeImageStorage
import com.depromeet.checkout.core.item.processing.AnalyzeJobHandler
import com.depromeet.checkout.core.item.processing.EmbedJobHandler
import com.depromeet.checkout.core.item.processing.FakeItemAnalyzer
import com.depromeet.checkout.core.item.processing.ItemAnalysis
import com.depromeet.checkout.core.job.FakeJobQueue
import com.depromeet.checkout.core.job.FakeProcessingJobRepository
import com.depromeet.checkout.core.job.JobCompletionService
import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobStatus
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.job.ProcessingJobService
import com.depromeet.checkout.core.job.ProcessingJobSettings
import com.depromeet.checkout.core.link.CollectLevel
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
import com.depromeet.checkout.core.member.TermsAction
import com.depromeet.checkout.core.member.TermsAgreement
import com.depromeet.checkout.core.member.TermsType
import com.depromeet.checkout.core.member.signUpAgreed
import com.depromeet.checkout.core.member.withdrawAndSignUpAgain
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 사용자가 메모를 써서 시작하는 메모 자동 분류(S-6 `classification`, PRD PROCESS-02). 저장물마다 한 번, 하루 한도까지이고
 * 결과가 나왔을 때만 한 번으로 센다. 메모 쓰기부터 워커가 끝낼 때까지 돌린다.
 */
class ItemMemoWrittenClassifyTest {
    private val clock = FixedClock(NOW)
    private val items = FakeSavedItemRepository()
    private val members = FakeMemberRepository()
    private val jobs = FakeProcessingJobRepository { items.findById(it)?.memberId }
    private val queue = FakeJobQueue()
    private val fetcher = FakeLinkContentFetcher()
    private val analyzer = FakeItemAnalyzer()
    private val consent = MemberConsentService(members)
    private val worker = ProcessingJobService(
        jobs,
        queue,
        listOf(
            AnalyzeJobHandler(items, jobs, fetcher, analyzer, consent, FakeImageStorage(), clock),
            EmbedJobHandler(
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
    private val settings =
        ItemLimitSettings(linkWeekly = 20, retryDaily = 5, reclassifyDaily = 2, imageWeekly = 50, imageBatch = 20)
    private val service = itemService(items, members, jobs, queue, settings, clock = clock)
    private val memberId = members.signUpAgreed("kakao-1")

    // 시작하는 저장물

    @Test
    fun `자동으로 기타가 된 저장물에 메모를 처음 쓰면 메모로만 분류해 카테고리를 바꾸고 한 번 쓴 것으로 센다`() {
        val itemId = etc()

        val result = write(itemId, "주말에 갈 카페")

        assertEquals(ItemMemoResult("주말에 갈 카페", MemoClassification.STARTED), result)
        assertEquals(ItemReclassifyState.IN_PROGRESS, service.detail(memberId, itemId).reclassify)
        assertEquals(JobReason.MEMO_WRITTEN, classifyJobs(itemId).single().reason)
        processAll()
        val item = items.findById(itemId)!!
        assertTrue(fetcher.requests.isEmpty())
        assertEquals("주말에 갈 카페", analyzer.requests.single().memo)
        assertEquals(Category.PLACE to CategorySource.AI, item.category to item.categorySource)
        assertEquals("제목" to ProcessStatus.DONE, item.title to item.processStatus)
        assertEquals(1, used())
    }

    @Test
    fun `링크만 저장된 자료와 정리 실패 저장물은 AI 가 고른 카테고리가 기타가 아니어도 분류한다`() {
        val linkOnly = put(category = Category.CONTENT, collectLevel = CollectLevel.LINK_MEMO)
        val failed = put(category = Category.CONTENT, status = ProcessStatus.FAILED)

        val results = listOf(linkOnly, failed).map { write(it, "주말에 갈 카페").classification }
        processAll()

        assertEquals(listOf(MemoClassification.STARTED, MemoClassification.STARTED), results)
        assertEquals(
            listOf(Category.PLACE, Category.PLACE),
            listOf(linkOnly, failed).map {
                items.findById(it)!!.category
            },
        )
    }

    @Test
    fun `원문을 읽어 AI 가 기타가 아닌 카테고리로 분류한 저장물은 메모를 써도 분류하지 않는다`() {
        val itemId = put(category = Category.CONTENT)

        val result = write(itemId, "주말에 갈 카페")

        assertEquals(MemoClassification.NONE, result.classification)
        assertTrue(classifyJobs(itemId).isEmpty())
    }

    @Test
    fun `자동 기타에 기타를 직접 고르면 상세 정보는 두고 직접 고른 것으로 기억해 메모를 써도 분류하지 않는다`() {
        val itemId = etc()
        items.put(items.findById(itemId)!!.copy(categoryData = DETAILS))

        service.chooseCategory(memberId, itemId, Category.ETC)

        assertEquals(CategorySource.USER, items.findById(itemId)!!.categorySource)
        assertEquals(DETAILS, items.findById(itemId)!!.categoryData)
        assertEquals(MemoClassification.NONE, write(itemId, "주말에 갈 카페").classification)
        assertTrue(classifyJobs(itemId).isEmpty())
    }

    @Test
    fun `직접 고른 카테고리를 다시 골라도 아무것도 바꾸지 않는다`() {
        val itemId = put(category = Category.ETC, source = CategorySource.USER)
        val before = items.findById(itemId)

        service.chooseCategory(memberId, itemId, Category.ETC)

        assertEquals(before, items.findById(itemId))
    }

    @Test
    fun `메모를 지울 때는 분류하지 않는다`() {
        val itemId = etc(memo = "담을 때 쓴 메모")

        assertEquals(ItemMemoResult(null, MemoClassification.NONE), write(itemId, null))
        assertTrue(classifyJobs(itemId).isEmpty())
    }

    // 저장물마다 한 번

    @Test
    fun `결과가 나온 뒤에는 메모를 고치거나 지웠다 다시 써도 분류하지 않고 결과가 기타여도 같다`() {
        val itemId = etc()
        analyzer.analysis = analysisOf(Category.ETC)
        write(itemId, "메모")
        processAll()

        val edited = write(itemId, "고친 메모")
        write(itemId, null)
        val rewritten = write(itemId, "다시 쓴 메모")

        assertEquals(
            listOf(MemoClassification.NONE, MemoClassification.NONE),
            listOf(edited.classification, rewritten.classification),
        )
        assertEquals(1, classifyJobs(itemId).size)
    }

    @Test
    fun `담을 때 함께 쓴 메모는 안 쓴 것이라 메모를 고치면 분류하고 같은 메모를 다시 저장하면 분류하지 않는다`() {
        val itemId = etc(memo = "담을 때 쓴 메모")
        finished(itemId, JobReason.INITIAL)

        assertEquals(MemoClassification.NONE, write(itemId, "담을 때 쓴 메모").classification)
        assertEquals(MemoClassification.STARTED, write(itemId, "고친 메모").classification)
    }

    @Test
    fun `정리 실패 직후 서버가 한 분류는 한 번과 하루 한도에 세지 않는다`() {
        val itemId = put(category = Category.ETC, status = ProcessStatus.FAILED, memo = "담을 때 쓴 메모")
        finished(itemId, JobReason.MEMO_CLASSIFY)

        assertEquals(0, used())
        assertEquals(MemoClassification.STARTED, write(itemId, "고친 메모").classification)
    }

    @Test
    fun `다시 정리하는 중에 쓴 메모는 분류하지 않고 다시 정리가 끝난 뒤 메모를 고치면 분류한다`() {
        val itemId = put(category = Category.ETC, status = ProcessStatus.FAILED)
        val retry = jobs.create(ProcessingJob.create(itemId, JobType.ANALYZE, JobReason.RETRY, clock.instant()))!!

        val during = write(itemId, "다시 정리 중에 쓴 메모")
        jobs.failUnfinished(retry.id!!, "TEST", null, clock.instant())
        clock.advance(Duration.ofMinutes(1))
        val after = write(itemId, "고친 메모")

        assertEquals(
            MemoClassification.NONE to MemoClassification.STARTED,
            during.classification to after.classification,
        )
    }

    // 분류 중

    @Test
    fun `분류 중에 메모를 지우면 결과 없이 끝나 세지 않고 다시 쓰면 분류한다`() {
        val itemId = etc()
        write(itemId, "메모")
        write(itemId, null)
        processAll()

        val job = classifyJobs(itemId).single()
        assertEquals(JobStatus.FAILED to ItemJobError.MEMO_CLASSIFY_NO_RESULT.name, job.status to job.lastErrorCode)
        assertTrue(analyzer.requests.isEmpty())
        assertEquals(0, used())
        assertNull(service.detail(memberId, itemId).reclassifyResult)
        assertEquals(MemoClassification.STARTED, write(itemId, "다시 쓴 메모").classification)
    }

    @Test
    fun `분류 중에 메모를 지웠다가 바로 같은 메모로 되돌려도 한 번만 분류하고 한 번만 센다`() {
        val itemId = etc()
        write(itemId, "메모")
        write(itemId, null)

        val restored = write(itemId, "메모")
        processAll()

        assertEquals(MemoClassification.STARTED, restored.classification)
        assertEquals(1, analyzer.requests.size)
        assertEquals(Category.PLACE, items.findById(itemId)!!.category)
        assertEquals(1, used())
    }

    @Test
    fun `메모 자동 분류를 지운 메모로 끝낸 뒤 카테고리가 기타가 아니었어도 그대로 둔다`() {
        val itemId = put(category = Category.CONTENT, collectLevel = CollectLevel.LINK_MEMO)
        write(itemId, "메모")
        write(itemId, null)
        processAll()

        assertEquals(Category.CONTENT, items.findById(itemId)!!.category)
    }

    @Test
    fun `분류 중에 카테고리를 직접 고르면 고른 값을 지키고 세지 않으며 오류로 보이지 않는다`() {
        val itemId = etc()
        write(itemId, "메모")
        service.chooseCategory(memberId, itemId, Category.SHOPPING)
        processAll()

        val item = items.findById(itemId)!!
        assertEquals(Category.SHOPPING to CategorySource.USER, item.category to item.categorySource)
        assertEquals(ItemJobError.MEMO_CLASSIFY_NO_RESULT.name, classifyJobs(itemId).single().lastErrorCode)
        assertEquals(0, used())
        assertNull(service.detail(memberId, itemId).reclassifyResult)
    }

    @Test
    fun `분류 중에 메모를 고치면 새 메모로 분류하고 합쳐서 한 번이다`() {
        val itemId = etc()
        write(itemId, "처음 메모")

        val edited = write(itemId, "고친 메모")
        processAll()

        assertEquals(MemoClassification.STARTED, edited.classification)
        assertEquals(listOf("고친 메모"), analyzer.requests.map { it.memo })
        assertEquals(1, used())
    }

    @Test
    fun `분류 중에 같은 메모를 다시 저장하면 하던 분류를 그대로 두고 시작했다고 답한다`() {
        val itemId = etc()
        write(itemId, "메모")

        val again = write(itemId, "메모")

        assertEquals(MemoClassification.STARTED, again.classification)
        assertEquals(1, classifyJobs(itemId).size)
    }

    @Test
    fun `메모를 고치는 사이 워커가 앞 분류를 끝냈으면 이미 한 번 쓴 것이라 새로 분류하지 않는다`() {
        val itemId = etc()
        write(itemId, "처음 메모")
        val jobId = classifyJobs(itemId).single().id!!
        jobs.beforeFailUnfinished = { _, now ->
            jobs.beforeFailUnfinished = null
            jobs.complete(jobId, jobs.start(jobId, now, now)!!, now)
        }

        val edited = write(itemId, "고친 메모")

        assertEquals(MemoClassification.NONE, edited.classification)
        assertEquals("고친 메모", items.findById(itemId)!!.memo)
        assertEquals(1, classifyJobs(itemId).size)
    }

    // 결과를 받지 못함

    @Test
    fun `오류로 끝나면 기타로 두고 세지 않으며 같은 메모를 다시 저장해도 분류한다`() {
        val itemId = etc()
        analyzer.failWith = AppException(LlmError.LLM_LIMIT_EXCEEDED)
        write(itemId, "메모")
        processAll()

        val detail = service.detail(memberId, itemId)
        assertEquals(Category.ETC to LastReclassifyResult.ERROR, detail.category to detail.reclassifyResult)
        assertEquals(0, used())
        assertEquals(MemoClassification.STARTED, write(itemId, "메모").classification)
    }

    @Test
    fun `시간을 넘긴 분류는 세지 않고 같은 메모를 다시 저장하면 새로 분류한다`() {
        val itemId = etc()
        write(itemId, "메모")
        startClassify(itemId)
        clock.advance(Duration.ofMinutes(6))

        assertEquals(MemoClassification.STARTED, write(itemId, "메모").classification)

        val (old, new) = classifyJobs(itemId)
        assertEquals(JobStatus.FAILED to JobStatus.QUEUED, old.status to new.status)
        assertEquals(0, used())
    }

    @Test
    fun `분류 중에 동의를 철회하면 결과 없이 끝나 세지 않고 다시 동의한 뒤 메모를 저장하면 분류한다`() {
        val itemId = etc()
        write(itemId, "메모")
        consentTo(TermsAction.WITHDRAWN)
        processAll()

        assertEquals(ItemJobError.RECLASSIFY_WITHDRAWN.name, classifyJobs(itemId).single().lastErrorCode)
        assertEquals(0, used())
        consentTo(TermsAction.AGREED)
        assertEquals(MemoClassification.STARTED, write(itemId, "메모").classification)
    }

    // 하루 한도

    @Test
    fun `하루 한도를 다 쓴 날은 메모만 저장하고 다음 날 같은 메모를 다시 저장하면 분류한다`() {
        repeat(2) { write(etc(), "메모 $it") }
        processAll()
        val itemId = etc()

        val limited = write(itemId, "메모")

        assertEquals(ItemMemoResult("메모", MemoClassification.LIMIT_REACHED), limited)
        assertEquals("메모", items.findById(itemId)!!.memo)
        assertTrue(classifyJobs(itemId).isEmpty())
        clock.advance(Duration.ofDays(1))
        assertEquals(MemoClassification.STARTED, write(itemId, "메모").classification)
    }

    @Test
    fun `분류 중인 것도 자리를 잡아 하루 한도를 넘겨 시작하지 않고 쓴 횟수로는 보이지 않는다`() {
        repeat(2) { write(etc(), "메모 $it") }

        val third = write(etc(), "메모")

        assertEquals(MemoClassification.LIMIT_REACHED, third.classification)
        assertEquals(0, used())
    }

    @Test
    fun `한도의 마지막 자리로 분류하는 중에 메모를 고쳐도 새 메모로 분류한다`() {
        write(etc(), "다른 저장물")
        processAll()
        val itemId = etc()
        write(itemId, "처음 메모")

        assertEquals(MemoClassification.STARTED, write(itemId, "고친 메모").classification)
    }

    @Test
    fun `한도를 다 쓴 날 정리 실패 직후 분류 중인 저장물의 메모를 고치면 하던 분류를 끊지 않고 새 메모로 고른다`() {
        repeat(2) { write(etc(), "메모 $it") }
        processAll()
        analyzer.requests.clear()
        val itemId = put(category = Category.ETC, status = ProcessStatus.FAILED, memo = "담을 때 쓴 메모")
        val job = jobs.create(ProcessingJob.create(itemId, JobType.ANALYZE, JobReason.MEMO_CLASSIFY, clock.instant()))!!
        worker.publish(job.id!!)

        val edited = write(itemId, "고친 메모")
        processAll()

        assertEquals(MemoClassification.STARTED, edited.classification)
        assertEquals(listOf("고친 메모"), analyzer.requests.map { it.memo })
        assertEquals(Category.PLACE, items.findById(itemId)!!.category)
    }

    @Test
    fun `이미 한 번 쓴 저장물도 정리 실패 직후 분류 중에 메모를 고치면 새 메모로 고르므로 시작했다고 답한다`() {
        val itemId = put(category = Category.ETC, status = ProcessStatus.FAILED, memo = "담을 때 쓴 메모")
        finished(itemId, JobReason.MEMO_WRITTEN)
        jobs.create(ProcessingJob.create(itemId, JobType.ANALYZE, JobReason.MEMO_CLASSIFY, clock.instant()))

        assertEquals(MemoClassification.STARTED, write(itemId, "고친 메모").classification)
        assertEquals(MemoClassification.NONE, write(itemId, null).classification)
        assertEquals(1, classifyJobs(itemId).size)
    }

    @Test
    fun `시간을 넘겨 오류로 보이는 분류는 하루 한도 자리를 차지하지 않는다`() {
        repeat(2) { n -> etc().also { write(it, "메모 $n") }.let(::startClassify) }
        clock.advance(Duration.ofMinutes(6))

        assertEquals(MemoClassification.STARTED, write(etc(), "메모").classification)
    }

    @Test
    fun `작업이 밀려 아직 시작하지 못한 분류는 5분이 지나도 하루 한도 자리를 차지하고 1시간이 지나면 비운다`() {
        repeat(2) { write(etc(), "메모 $it") }
        clock.advance(Duration.ofMinutes(6))
        assertEquals(MemoClassification.LIMIT_REACHED, write(etc(), "메모").classification)

        clock.advance(Duration.ofMinutes(54))

        assertEquals(MemoClassification.STARTED, write(etc(), "메모").classification)
    }

    @Test
    fun `동의를 철회해 결과 없이 끝날 분류는 다시 동의한 뒤 하루 한도 자리를 차지하지 않는다`() {
        repeat(2) { write(etc(), "메모 $it") }
        consentTo(TermsAction.WITHDRAWN)
        consentTo(TermsAction.AGREED)

        assertEquals(MemoClassification.STARTED, write(etc(), "메모").classification)
    }

    @Test
    fun `직접 고르거나 지워 결과 없이 끝날 분류는 하루 한도 자리를 차지하지 않는다`() {
        val (deleted, chosen) = List(2) { etc() }
        listOf(deleted, chosen).forEach { write(it, "메모") }
        service.delete(memberId, deleted)
        service.chooseCategory(memberId, chosen, Category.SHOPPING)

        val results = List(3) { write(etc(), "메모").classification }

        assertEquals(
            listOf(MemoClassification.STARTED, MemoClassification.STARTED, MemoClassification.LIMIT_REACHED),
            results,
        )
    }

    @Test
    fun `분류 중에 메모를 지워도 끝나기 전에는 자리를 지켜 메모를 되살려도 하루 한도를 넘지 않는다`() {
        val itemId = etc()
        write(etc(), "다른 메모")
        write(itemId, "메모")
        write(itemId, null)

        val other = write(etc(), "메모")
        write(itemId, "되살린 메모")
        processAll()

        assertEquals(MemoClassification.LIMIT_REACHED, other.classification)
        assertEquals(2, used())
    }

    @Test
    fun `자정 전에 시작한 분류는 분류 중이어도 다음 날 한도 자리를 차지하지 않는다`() {
        clock.advance(Duration.between(NOW, MIDNIGHT.minusSeconds(60)))
        repeat(2) { write(etc(), "메모 $it") }
        clock.advance(Duration.ofMinutes(2))

        assertEquals(MemoClassification.STARTED, write(etc(), "메모").classification)
    }

    @Test
    fun `앞 요청을 기다리다 자정을 넘기면 다음 날 한도로 본다`() {
        repeat(2) { write(etc(), "메모 $it") }
        processAll()
        val itemId = etc()
        clock.advance(Duration.between(NOW, MIDNIGHT.minusSeconds(1)))
        members.beforeLock = { clock.advance(Duration.ofSeconds(2)) }

        assertEquals(MemoClassification.STARTED, write(itemId, "메모").classification)
    }

    @Test
    fun `한도를 다 쓴 날 메모를 고치는 사이 워커가 옛 메모로 분류를 끝냈어도 다음 날 같은 메모를 다시 저장하면 분류한다`() {
        repeat(2) { write(etc(), "메모 $it") }
        processAll()
        val itemId = put(category = Category.ETC, status = ProcessStatus.FAILED, memo = "옛 메모")
        classifiedByServerWhileWriting(itemId)
        assertEquals(MemoClassification.LIMIT_REACHED, write(itemId, "새 메모").classification)
        clock.advance(Duration.ofDays(1))

        assertEquals(MemoClassification.STARTED, write(itemId, "새 메모").classification)
    }

    @Test
    fun `이미 한 번 쓴 저장물의 메모를 고치는 사이 워커가 옛 메모로 분류를 끝냈으면 시작했다고 답하지 않는다`() {
        val itemId = put(category = Category.ETC, status = ProcessStatus.FAILED, memo = "옛 메모")
        finished(itemId, JobReason.MEMO_WRITTEN)
        classifiedByServerWhileWriting(itemId)

        assertEquals(ItemMemoResult("새 메모", MemoClassification.NONE), write(itemId, "새 메모"))
        assertEquals(1, classifyJobs(itemId).size)
    }

    @Test
    fun `메모를 저장하는 사이 카테고리를 직접 고르면 메모만 저장하고 분류하지 않는다`() {
        val itemId = etc()
        jobs.afterFindLatestAnalyze = {
            jobs.afterFindLatestAnalyze = null
            items.changeCategory(itemId, Category.SHOPPING, clock.instant())
        }

        assertEquals(ItemMemoResult("메모", MemoClassification.NONE), write(itemId, "메모"))
        assertTrue(classifyJobs(itemId).isEmpty())
    }

    @Test
    fun `메모를 지워 결과 없이 끝난 뒤 한도를 다 쓴 날 메모를 다시 써도 오류로 보이지 않는다`() {
        val itemId = etc()
        write(itemId, "메모")
        write(itemId, null)
        processAll()
        repeat(2) { write(etc(), "메모 $it") }
        processAll()

        assertEquals(MemoClassification.LIMIT_REACHED, write(itemId, "다시 쓴 메모").classification)
        assertNull(service.detail(memberId, itemId).reclassifyResult)
    }

    @Test
    fun `탈퇴하고 같은 계정으로 다시 가입해도 오늘 쓴 횟수를 이어 센다`() {
        repeat(2) { write(etc(), "메모 $it") }
        processAll()
        val after = members.withdrawAndSignUpAgain(memberId)
        val itemId = items.put(savedItem(memberId = after, category = Category.ETC, createdAt = SAVED_AT)).id!!

        assertEquals(2, service.limits(after).reclassify.used)
        assertEquals(MemoClassification.LIMIT_REACHED, service.writeMemo(after, itemId, "메모").classification)
    }

    private fun write(itemId: Long, memo: String?): ItemMemoResult = service.writeMemo(memberId, itemId, memo)

    private fun used(): Int = service.limits(memberId).reclassify.used

    private fun etc(memo: String? = null): Long = put(category = Category.ETC, memo = memo)

    private fun put(
        category: Category,
        source: CategorySource = CategorySource.AI,
        status: ProcessStatus = ProcessStatus.DONE,
        collectLevel: CollectLevel = CollectLevel.AUTO,
        memo: String? = null,
    ): Long = items.put(
        savedItem(
            memberId = memberId,
            category = category,
            categorySource = source,
            processStatus = status,
            failCode = ItemFailReason.TEMPORARY.takeIf { status == ProcessStatus.FAILED },
            collectLevel = collectLevel,
            memo = memo,
            memoWrittenAt = memo?.let { SAVED_AT },
            createdAt = SAVED_AT,
        ),
    ).id!!

    private fun classifyJobs(itemId: Long): List<ProcessingJob> = jobs.all().filter {
        it.savedItemId == itemId &&
            it.jobType == JobType.ANALYZE &&
            it.reason == JobReason.MEMO_WRITTEN
    }
        .sortedBy { it.id }

    private fun startClassify(itemId: Long) {
        jobs.start(classifyJobs(itemId).single().id!!, clock.instant(), clock.instant())
    }

    /** [reason] 의 정리 작업이 끝난 상태로 만든다. */
    private fun finished(itemId: Long, reason: JobReason) {
        val now = clock.instant()
        val jobId = jobs.create(ProcessingJob.create(itemId, JobType.ANALYZE, reason, now))!!.id!!
        jobs.complete(jobId, jobs.start(jobId, now, now)!!, now)
    }

    /** 정리 실패 직후 서버가 시작한 분류를, 메모를 고치려고 진행 중인지 읽은 직후 워커가 옛 메모로 끝내게 한다. */
    private fun classifiedByServerWhileWriting(itemId: Long) {
        val job = jobs.create(ProcessingJob.create(itemId, JobType.ANALYZE, JobReason.MEMO_CLASSIFY, clock.instant()))!!
        jobs.afterFindLatestAnalyze = {
            jobs.afterFindLatestAnalyze = null
            clock.advance(Duration.ofSeconds(1))
            jobs.complete(job.id!!, jobs.start(job.id, clock.instant(), clock.instant())!!, clock.instant())
            clock.advance(Duration.ofSeconds(1))
        }
    }

    private fun analysisOf(category: Category) = ItemAnalysis(
        category = category,
        summary = null,
        keywords = emptyList(),
        categoryData = null,
        promptVersion = "test-v1",
    )

    private fun consentTo(action: TermsAction) {
        clock.advance(Duration.ofSeconds(1))
        members.appendTermsAgreements(
            memberId,
            listOf(
                TermsAgreement(TermsType.AI_TRANSFER, TermsType.AI_TRANSFER.currentVersion, action, clock.instant()),
            ),
            clock.instant(),
        )
        clock.advance(Duration.ofSeconds(1))
    }

    /** 큐에 남은 작업을 모두 처리한다. */
    private fun processAll() {
        generateSequence { queue.receive(1).singleOrNull() }.forEach { worker.process(it) }
    }

    companion object {
        private val NOW = Instant.parse("2026-12-12T03:00:00Z")

        /** [NOW] 다음 한국 시간 자정. */
        private val MIDNIGHT = Instant.parse("2026-12-12T15:00:00Z")
        private val DETAILS = mapOf("place" to "서울")
        private val SAVED_AT = Instant.parse("2026-12-01T00:00:00Z")
    }
}
