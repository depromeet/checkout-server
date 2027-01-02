package com.depromeet.checkout.core.item.processing

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.common.error.causeName
import com.depromeet.checkout.core.image.ImageStorage
import com.depromeet.checkout.core.item.AnalysisResult
import com.depromeet.checkout.core.item.Category
import com.depromeet.checkout.core.item.CategorySource
import com.depromeet.checkout.core.item.ItemFailReason
import com.depromeet.checkout.core.item.ItemJobError
import com.depromeet.checkout.core.item.ItemType
import com.depromeet.checkout.core.item.ProcessStatus
import com.depromeet.checkout.core.item.ReclassifyTimeLimit
import com.depromeet.checkout.core.item.SavedItem
import com.depromeet.checkout.core.item.SavedItemKeyword
import com.depromeet.checkout.core.item.SavedItemRepository
import com.depromeet.checkout.core.item.checkRetryConsent
import com.depromeet.checkout.core.item.linkErrorAsJobFailure
import com.depromeet.checkout.core.item.llmErrorAsJobFailure
import com.depromeet.checkout.core.job.JobFailure
import com.depromeet.checkout.core.job.JobHandler
import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobResult
import com.depromeet.checkout.core.job.JobStatus
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.job.ProcessingJobRepository
import com.depromeet.checkout.core.link.CollectLevel
import com.depromeet.checkout.core.link.FetchMiss
import com.depromeet.checkout.core.link.FetchedLink
import com.depromeet.checkout.core.link.LinkContentFetcher
import com.depromeet.checkout.core.link.LinkError
import com.depromeet.checkout.core.link.LinkSites
import com.depromeet.checkout.core.link.Platform
import com.depromeet.checkout.core.llm.LlmError
import com.depromeet.checkout.core.member.MemberConsentService
import org.slf4j.LoggerFactory
import java.time.Clock
import java.time.Instant

/**
 * ANALYZE 작업: 링크 수집 → LLM 분석 → 결과 · 주제어 저장과 EMBED 작업 등록. 외부 호출은 [handle] 에서 트랜잭션 밖으로 하고,
 * 저장은 [JobResult] 로 돌려줘 작업 완료와 한 트랜잭션에서 한다.
 *
 * 인스타그램 게시물 · 릴스는 글을 받았으면 제목도 AI 가 만들고 대표 이미지를 우리 저장소에 복사한다([ThumbnailCopier]). 읽지 못했거나 글이
 * 없으면 정리 실패가 아니라 링크만 남는다(PRD 4-1). 전에 글로 정리한 게시물을 다시 읽지 못했거나 그사이 글이
 * 없어졌으면 그 결과를 지킨다.
 *
 * 원문에 접근할 수 없는 링크(비공개 · 없는 페이지 · 접근 거절)는 정리 실패가 아니라 링크만 저장된 자료로 끝낸다(PRD 4-1 정리 실패). 메모가 있으면
 * 메모로만 카테고리를 고른다. 전에 원문을 읽은 적이 있으면 그때의 결과를 지키고, 카테고리는 AI 가 고른 기타일 때만 바꾼다.
 *
 * 이미지는 받아 올 원문이 없어 수집을 건너뛴다. 이미지 내용은 아직 분석하지 않고, 내용을 받지 못한 링크처럼 메모로만 카테고리를 고른다.
 *
 * 재분류(CATEGORY_CHANGED)는 실행할 때 저장물이 아직 재분류 대상([SavedItem.canReclassify])일 때만 분석한다. 요청하고 5분이 지났으면
 * 분석하지 않고 결과도 저장하지 않는다([ReclassifyTimeLimit]). 요청한 뒤 외부 AI 전송 동의를 철회한 적이 있으면 결과 없이 끝낸다
 * ([ItemJobError.RECLASSIFY_WITHDRAWN]). 둘 다 실행할 때와 결과를 저장하기 전에 보고, 철회를 먼저 본다.
 *
 * 메모 자동 분류(MEMO_CLASSIFY · MEMO_WRITTEN)는 링크를 다시 받지 않고 메모로만 카테고리를 골라 카테고리만 저장한다. 5분 제한 · 철회는 재분류와 같다.
 * 실행할 때 저장물이 아직 메모 자동 분류 대상([SavedItem.startsMemoClassify])일 때만 분석한다. 직접 골랐거나 메모를 지웠으면 결과 없이 끝나고,
 * 사용자가 메모를 써서 시작한 것(MEMO_WRITTEN)은 세지 않도록 실패([ItemJobError.MEMO_CLASSIFY_NO_RESULT])로 끝낸다.
 *
 * 처음 정리 · 다시 정리(INITIAL · RETRY)만 저장물의 화면 상태를 바꾼다. 정리 완료(DONE)는 벡터를 저장할 때 바꾼다([EmbedJobHandler]).
 *
 * 카테고리가 있는 정리 실패 저장물의 다시 정리([SavedItem.keepsCollectionOnRetry], 실행할 때의 저장물로 본다)는 정리 중으로 바꾸지 않고
 * 원문 결과를 저장한다. 카테고리(출처 · 카테고리 정보 포함)는 AI 가 고른 기타일 때만 새로 찾은 것으로 바꾸고 그 밖에는 그대로 둔다.
 * 실패하면 정리 실패 그대로 실패 원인만 바꾼다. 요청한 뒤 외부 AI 전송 동의를 철회한 적이 있으면 결과 없이 끝내고
 * ([ItemJobError.RETRY_WITHDRAWN]) 다시 동의해도 이어 가지 않는다. 철회는 실행할 때와 결과를 저장하기 전에 본다(spec `be/api-import.md` I-3, PRD COMMON-03).
 * 이 저장물이 벡터 만들기만 실패했고 카테고리가 AI 가 고른 기타가 아니면 수집 · 분석 없이 벡터 작업만 만든다([onlyEmbeddingFailed]).
 *
 * 외부 AI 로 보낼 수 없는 회원([MemberConsentService.isAiTransferAllowed])이면 수집 · 분석 없이 작업만 끝낸다. 시작할 때 정리 중으로
 * 바꾸지 않고, 시작한 뒤 철회했으면 작업을 끝낼 때 정리 전(PENDING)으로 되돌린다. 정리 실패로는 바꾸지 않는다.
 * 작업을 끝낼 때 그사이 다시 동의했으면 정리 작업을 다시 넣는다([pauseForAiTransferWithdrawal]).
 */
class AnalyzeJobHandler(
    private val itemRepository: SavedItemRepository,
    private val jobRepository: ProcessingJobRepository,
    private val fetcher: LinkContentFetcher,
    private val analyzer: ItemAnalyzer,
    private val consentService: MemberConsentService,
    images: ImageStorage,
    private val clock: Clock,
) : JobHandler {
    private val thumbnails = ThumbnailCopier(itemRepository, fetcher, images)

    override val jobType = JobType.ANALYZE

    override fun onStart(job: ProcessingJob) {
        if (!job.changesScreenStatus()) return
        val item = itemRepository.findById(job.savedItemId)
        if (item != null && job.keepsCollection(item)) return
        val memberId = item?.memberId
        if (memberId != null && !consentService.isAiTransferAllowed(memberId)) return
        itemRepository.startProcessing(job.savedItemId, clock.instant())
    }

    override fun handle(job: ProcessingJob): JobResult {
        val item = itemRepository.findById(job.savedItemId)?.takeIf { it.deletedAt == null }
            ?: throw JobFailure(ItemJobError.ITEM_DELETED)

        // 메모를 지워 재료가 없으면 시간 초과 · 철회보다 먼저 카테고리를 바꾸지 않고 끝낸다(spec `be/api-collection.md` S-9 '분류하는 동안 메모를 지워').
        if (job.reason.isMemoClassify && !item.startsMemoClassify(item.memo)) {
            // 메모를 써서 시작한 분류는 DONE 이면 한 번 쓴 것으로 세므로, 결과가 없으면 실패로 끝낸다.
            if (job.reason == JobReason.MEMO_WRITTEN) throw JobFailure(ItemJobError.MEMO_CLASSIFY_NO_RESULT)
            log.info("메모 자동 분류할 저장물이 아니게 되어 건너뛴다: jobId={}, savedItemId={}", job.id, item.id)
            return JobResult.NOTHING
        }
        val keepsCollection = job.keepsCollection(item)
        if (job.classifies()) {
            checkReclassify(job, item.memberId)
        } else if (keepsCollection) {
            consentService.checkRetryConsent(job, item.memberId, log)
        } else if (!consentService.isAiTransferAllowed(item.memberId)) {
            log.info("외부 AI 로 보낼 수 없는 회원이라 분석을 건너뛴다: jobId={}, savedItemId={}", job.id, item.id)
            return pauseIfWithdrawn(job)
        }
        // 시작할 때 철회 상태라 정리 중으로 바꾸지 않았는데 그사이 다시 동의했으면 여기서 맞춘다.
        // 정리 완료는 이어지는 벡터 작업이 정리 중인 저장물에만 하고, 다시 동의할 때의 이어 가기는 이 작업이 실행 중이라 넣지 못한다.
        // 정리 전인 저장물만 바꾼다. 실행 중에 정리 5분 마감으로 정리 실패가 된 저장물을 정리 중으로 되돌리지 않는다.
        if (job.changesScreenStatus() && !keepsCollection && item.processStatus == ProcessStatus.PENDING) {
            itemRepository.startProcessing(item.id!!, clock.instant())
        }
        // 재분류 중에 카테고리를 직접 고르면 고른 값을 따르고 재분류 결과는 버린다(PRD PROCESS-02). 결과를 저장할 때 version 이
        // 어긋나 다시 실행되는 때도 여기서 끝난다.
        if (job.reason == JobReason.CATEGORY_CHANGED && !item.canReclassify()) {
            log.info("재분류할 저장물이 아니게 되어 건너뛴다: jobId={}, savedItemId={}", job.id, item.id)
            return JobResult.NOTHING
        }
        if (job.reason.isMemoClassify) return classifyByMemo(job, item)
        if (keepsCollection && onlyEmbeddingFailed(job, item)) return embedOnly(job, item)

        val fetched = if (item.itemType == ItemType.IMAGE) null else fetch(job, item)
        val analysis = analyze(job, item, fetched)
        // 전에 원문을 읽은 저장물(벡터 단계에서 실패했거나 동의 철회로 멈춘 뒤의 정리 등)에 이번에는 접근할 수 없으면 있던 결과를 지킨다.
        val keepsContent = fetched?.miss == FetchMiss.BLOCKED && item.hasReadContent()
        // 사용자가 고른 카테고리는 덮지 않는다. 분석기를 부르지 않았으면(분류할 재료가 없음) 지금 카테고리를 그대로 두고, 없으면 기타로 둔다.
        // 컬렉션에 남긴 다시 정리와 전에 읽은 결과를 지키는 정리는 AI 가 고른 카테고리도 기타(정리 실패 · 메모 자동 분류)만 바꾸고 나머지는 그대로 둔다.
        val onlyEtc = keepsCollection || keepsContent
        val found = analysis?.takeIf {
            if (onlyEtc) item.hasReclassifiableCategory() else item.categorySource != CategorySource.USER
        }
        // 인스타그램 게시물의 제목은 AI 가 만들고, 대표 이미지는 주소가 만료돼 파일로 복사한다. 화면 상태를 바꾸는 정리에서만 복사한다.
        val post = fetched?.takeIf { it.instagramPost }
        if (job.changesScreenStatus()) post?.ogImageUrl?.let { thumbnails.copy(job, item, it) }
        // 전에 글로 정리한 게시물을 다시 읽지 못했거나(막힘 · 비공개 · 지워짐) 글이 없어졌으면 있던 요약 · 주제어 · 수집 수준을 지킨다.
        // 원문을 저장하지 않아 지우면 되살릴 수 없다. 게시물의 제목은 글로 정리했을 때만 생긴다.
        val keepsPost = item.title != null &&
            (fetched?.miss == FetchMiss.POST_UNREADABLE || fetched?.miss == FetchMiss.POST_WITHOUT_TEXT)
        val keepsResult = keepsContent || keepsPost
        val fetchedTitle = if (post != null) analysis?.title else fetched?.title
        val fetchedImageUrl = if (post != null) null else fetched?.ogImageUrl
        val result = AnalysisResult(
            title = (fetchedTitle ?: item.title)?.take(SavedItem.TITLE_MAX),
            ogImageUrl = fetchedImageUrl?.takeIf { it.length <= SavedItem.OG_IMAGE_URL_MAX } ?: item.ogImageUrl,
            platform = fetched?.platform ?: item.platform,
            collectLevel = fetched?.collectLevel?.takeIf { !keepsResult } ?: item.collectLevel,
            category = found?.category ?: item.category ?: Category.ETC,
            categorySource = if (found != null) CategorySource.AI else item.categorySource ?: CategorySource.AI,
            summary = if (keepsResult) item.summary else analysis?.summary,
            categoryData = if (found != null) found.categoryData else item.categoryData,
            promptVersion = if (keepsResult) {
                found?.promptVersion ?: item.promptVersion
            } else {
                analysis?.promptVersion ?: NO_LLM_VERSION
            },
        )
        val keywords =
            analysis?.keywords.orEmpty().map { it.take(SavedItemKeyword.KEYWORD_MAX) }.filter { it.isNotBlank() }

        return JobResult {
            val now = clock.instant()
            if (job.classifies()) {
                // 분석하는 동안 철회했거나 5분이 지났으면 결과를 버린다. 회원 행은 잠그지 않는다. 이 트랜잭션은 작업 행을 먼저 바꿨고
                // S-6 · I-3 은 회원 행을 잠근 뒤 작업 행을 바꿔, 잠그면 서로 기다릴 수 있다. 저장과 같은 순간 커밋된 철회는 놓칠 수 있다.
                checkReclassify(job, item.memberId)
            } else if (keepsCollection) {
                // 분석하는 동안 철회했으면 결과를 버린다. 회원 행을 잠그지 않는 이유는 재분류와 같다.
                consentService.checkRetryConsent(job, item.memberId, log)
            }
            saveResult(item, result, now)
            if (!keepsResult) itemRepository.replaceKeywords(item.id!!, keywords, now)
            jobRepository.create(ProcessingJob.create(item.id!!, JobType.EMBED, job.reason, now))?.id
        }
    }

    /**
     * 처음 정리 · 다시 정리가 실패로 끝나면 저장물을 정리 실패로 끝내고 메모 자동 분류를 시작한다([failAndClassifyMemo]).
     * 재분류 · 메모 자동 분류가 실패로 끝나면 카테고리만 기타로 둔다([fallBackToEtc]).
     */
    override fun onFailed(job: ProcessingJob, failure: JobFailure): List<Long> {
        if (failure.errorCode == ItemJobError.ITEM_DELETED.name ||
            failure.errorCode == ItemJobError.RETRY_WITHDRAWN.name
        ) {
            return emptyList()
        }
        if (job.classifies()) {
            fallBackToEtc(job, failure)
            return emptyList()
        }
        if (!job.changesScreenStatus()) return emptyList()
        return failAndClassifyMemo(job, failReasonOf(failure), itemRepository, jobRepository, clock.instant(), log)
    }

    /**
     * 카테고리가 있는 정리 실패 저장물이 벡터 만들기만 실패한 것인가. 이 작업 앞의 처음 정리 · 다시 정리 작업이 끝났으면(DONE) 원문 결과는
     * 이미 저장돼 있고 실패한 것은 이어진 벡터 작업이다. 메모 자동 분류는 원문을 정리하지 않으므로 보지 않는다.
     * 외부 AI 로 보낼 수 없어 결과 없이 DONE 이 된 정리 작업은 저장물을 정리 전으로 두고, 이어 갈 때 새 작업이 생겨 여기에 걸리지 않는다.
     *
     * AI 가 고른 기타([SavedItem.hasReclassifiableCategory])는 아니라고 본다. 다시 정리로 알맞은 카테고리를 찾아야 해 처음부터 다시 한다.
     */
    private fun onlyEmbeddingFailed(job: ProcessingJob, item: SavedItem): Boolean = !item.hasReclassifiableCategory() &&
        jobRepository.findProcessingAnalyzeBefore(job.savedItemId, job.id!!)?.status == JobStatus.DONE

    /**
     * 수집 · 분석 없이 벡터 작업만 만든다. 다시 정리 횟수 · 요청 시각 · 5분 마감이 모두 다시 정리의 정리 작업을 세므로 정리 작업은 그대로 두고
     * 할 일만 줄인다. 저장물은 바꾸지 않는다.
     */
    private fun embedOnly(job: ProcessingJob, item: SavedItem): JobResult {
        log.info("벡터 만들기만 실패한 저장물이라 수집 · 분석을 건너뛴다: jobId={}, savedItemId={}", job.id, item.id)
        return JobResult {
            consentService.checkRetryConsent(job, item.memberId, log)
            jobRepository.create(ProcessingJob.create(item.id!!, JobType.EMBED, job.reason, clock.instant()))?.id
        }
    }

    /**
     * 메모로만 카테고리를 고르고 카테고리만 저장한다. 제목 · 요약 · 주제어 · 처리 상태 · 실패 원인은 그대로 둔다. 메모가 없으면 분석하지 않고 카테고리를 바꾸지 않은 채 끝난다.
     * 그사이 메모가 바뀌면 새 작업이 이 작업을 끝내거나, 새로 시작하지 않으면 이 작업이 새 메모로 고른다(`ItemWriteService.changeMemo`).
     * 그래서 저장할 때 version 이 어긋나면 다시 실행해 새로 읽는다.
     */
    private fun classifyByMemo(job: ProcessingJob, item: SavedItem): JobResult {
        val request = AnalysisRequest(
            memberId = item.memberId,
            processingJobId = job.id!!,
            url = item.originalUrl?.let(::urlForAi),
            title = null,
            author = null,
            description = null,
            body = null,
            memo = item.memo,
        )
        val analysis = llmErrorAsJobFailure { analyzer.analyze(request) }
        val result = AnalysisResult(
            title = item.title,
            ogImageUrl = item.ogImageUrl,
            platform = item.platform,
            collectLevel = item.collectLevel,
            category = analysis.category,
            categorySource = CategorySource.AI,
            summary = item.summary,
            categoryData = analysis.categoryData,
            promptVersion = analysis.promptVersion,
        )
        return JobResult {
            checkReclassify(job, item.memberId)
            saveResult(item, result, clock.instant())
            null
        }
    }

    /**
     * 결과를 저장한다. 저장하지 못했으면 그사이 지웠는지 보고 실패 코드를 가른다. 버전이 어긋난 것이면 다시 실행해 새로 읽는다.
     * 사용자 값(직접 고른 카테고리, 메모)은 덮지 않는다.
     */
    private fun saveResult(item: SavedItem, result: AnalysisResult, now: Instant) {
        if (itemRepository.saveAnalysisResult(item.id!!, item.version, result, now) > 0) return
        if (itemRepository.findById(item.id)?.deletedAt != null) {
            throw JobFailure(ItemJobError.ITEM_DELETED)
        }
        throw JobFailure(ItemJobError.ITEM_VERSION_CONFLICT)
    }

    /**
     * 링크를 받는다. 원문에 접근할 수 없으면 내용 없이 링크만 저장하는 결과(BLOCKED, 수집 수준 LINK_MEMO)로 바꾸고, 그 밖의 누락은 본문 없이
     * 진행한다. 둘 다 사유를 남긴다. 주소 · 호스트는 남기지 않는다.
     */
    private fun fetch(job: ProcessingJob, item: SavedItem): FetchedLink {
        val url = checkNotNull(item.originalUrl)
        val fetched = linkErrorAsJobFailure {
            try {
                fetcher.fetch(url)
            } catch (e: AppException) {
                if (e.errorCode !in ACCESS_DENIED_ERRORS) throw e
                log.info(
                    "원문에 접근할 수 없어 링크만 저장한다: jobId={}, savedItemId={}, cause={}, detail={}",
                    job.id,
                    item.id,
                    causeName(e),
                    e.detail,
                )
                return linkOnly(url, item.platform)
            }
        }
        val miss = fetched.miss ?: return fetched
        log.info(
            "링크 내용을 받지 못해 본문 없이 진행한다: jobId={}, savedItemId={}, miss={}, detail={}",
            job.id,
            item.id,
            miss,
            fetched.missDetail,
        )
        return if (miss == FetchMiss.BLOCKED) linkOnly(fetched.finalUrl, fetched.platform) else fetched
    }

    /** 원문에 접근할 수 없는 링크의 수집 결과. 제목도 없이 링크만 남는다(PRD 4-1 '플랫폼별 정리 결과'의 노션 비공개 페이지). */
    private fun linkOnly(url: String, platform: Platform) = FetchedLink(
        finalUrl = url,
        platform = platform,
        collectLevel = CollectLevel.LINK_MEMO,
        title = null,
        author = null,
        description = null,
        body = null,
        ogImageUrl = null,
        miss = FetchMiss.BLOCKED,
    )

    /** 외부 AI 로 보낼 주소. 인스타그램 게시물이면 받을 때처럼 아이디와 `?` 뒤 값을 뺀다. */
    private fun urlForAi(url: String): String = LinkSites.instagramPostUrl(url) ?: url

    /**
     * 수집한 텍스트가 없으면(이미지면 [fetched] 가 null) 메모로만 분석하고 요약은 비운다. 메모도 없으면 LLM 을 부르지 않고 null 이다.
     * 그러면 카테고리를 정할 재료가 없어, 카테고리가 없던 저장물은 AI 가 고른 기타가 된다(PRD PROCESS-02).
     */
    private fun analyze(job: ProcessingJob, item: SavedItem, fetched: FetchedLink?): ItemAnalysis? {
        val text = fetched?.takeIf { link ->
            link.miss == null && listOf(link.title, link.description, link.body).any { !it.isNullOrBlank() }
        }
        if (text == null && item.memo.isNullOrBlank()) return null
        val request = AnalysisRequest(
            memberId = item.memberId,
            processingJobId = job.id!!,
            url = fetched?.finalUrl?.let(::urlForAi),
            title = text?.title,
            author = text?.author,
            description = text?.description,
            body = text?.body,
            memo = item.memo,
            instagramPost = text?.instagramPost == true,
        )
        val analysis = llmErrorAsJobFailure { analyzer.analyze(request) }
        return if (text != null) analysis else analysis.copy(summary = null)
    }

    /**
     * 재분류가 끝났는지 본다. 요청부터 끝날 때까지 철회했으면 결과 없이([ItemJobError.RECLASSIFY_WITHDRAWN], 다시 동의해도 이어 가지 않는다),
     * 요청하고 5분이 지났으면 시간 초과([ItemJobError.RECLASSIFY_TIME_LIMIT])로 끝난다(spec `be/api-collection.md` S-9). 철회를 먼저 보고,
     * 5분이 지난 뒤의 철회는 보지 않는다([ReclassifyTimeLimit.endsByWithdrawal]). 상세가 결과를 나누도록 실패 코드로 남긴다.
     */
    private fun checkReclassify(job: ProcessingJob, memberId: Long) {
        val now = clock.instant()
        val until = ReclassifyTimeLimit.consentUntil(job.createdAt, now)
        if (!consentService.keptAiTransferConsent(memberId, job.createdAt, until)) {
            log.info("재분류를 요청한 뒤 철회해 결과 없이 끝낸다: jobId={}, savedItemId={}", job.id, job.savedItemId)
            throw JobFailure(ItemJobError.RECLASSIFY_WITHDRAWN)
        }
        if (until != null) throw JobFailure(ItemJobError.RECLASSIFY_TIME_LIMIT)
    }

    /** 처음 정리 · 다시 정리만 정리 전으로 두거나 다시 넣는다([pauseForAiTransferWithdrawal]). 메모 수정 정리 작업은 작업만 끝낸다. */
    private fun pauseIfWithdrawn(job: ProcessingJob): JobResult {
        if (!job.changesScreenStatus()) return JobResult.NOTHING
        return JobResult {
            pauseForAiTransferWithdrawal(
                job,
                itemRepository,
                jobRepository,
                consentService,
                clock.instant(),
            )
        }
    }

    /**
     * 자동 분류가 오류로 끝나면(시도 3번 뒤 실패, 5분 제한) 카테고리를 AI 가 고른 기타로 둔다(PRD PROCESS-02 '자동 분류 오류').
     * 동의 철회 · 메모 지움으로 결과 없이 끝났거나 새 메모로 다시 분류하려고 끝낸 작업이면 그대로 둔다. 그사이 카테고리를 직접 골랐으면 저장소 조건에서 걸러진다.
     */
    private fun fallBackToEtc(job: ProcessingJob, failure: JobFailure) {
        if (failure.errorCode == ItemJobError.RECLASSIFY_WITHDRAWN.name ||
            failure.errorCode == ItemJobError.MEMO_CLASSIFY_SUPERSEDED.name ||
            failure.errorCode == ItemJobError.MEMO_CLASSIFY_NO_RESULT.name
        ) {
            return
        }
        val item = itemRepository.findById(job.savedItemId) ?: return
        if (item.deletedAt != null || !item.isAutoClassifyTarget()) return
        // 실패를 기록한 뒤 후처리 전에 새 분류 작업이 생겼으면 그 작업이 결과를 정한다. 앞 작업의 실패로 새 결과를 덮지 않는다.
        if (jobRepository.findLatestAnalyze(item.id!!)?.id != job.id) return
        // 요청부터 실패까지(5분을 넘었으면 5분까지) 철회했으면 다른 오류로 실패했어도 결과 없이 끝난 것이다(`ReclassifyProgress` 와 같은 기준).
        val failedAt = minOf(clock.instant(), job.createdAt.plus(ReclassifyTimeLimit.LIMIT))
        if (!consentService.keptAiTransferConsent(item.memberId, job.createdAt, failedAt)) return
        // 메모를 지워 재료가 없어진 메모 자동 분류는 오류가 아니다. 카테고리를 그대로 둔다.
        if (job.reason.isMemoClassify && !item.startsMemoClassify(item.memo)) return
        itemRepository.fallBackToEtc(job.savedItemId, clock.instant())
        log.info(
            "자동 분류가 오류로 끝나 기타로 둔다: jobId={}, savedItemId={}, code={}",
            job.id,
            job.savedItemId,
            failure.errorCode,
        )
    }

    /** 전에 원문을 읽어 정리한 저장물인가. 읽었으면 제목이나 요약이 있다. 링크만 저장된 자료의 제목(사이트 이름)은 읽은 것이 아니다. */
    private fun SavedItem.hasReadContent() =
        collectLevel != CollectLevel.LINK_MEMO && (title != null || summary != null)

    private fun ProcessingJob.changesScreenStatus() = reason.isProcessing

    /** 카테고리가 있는 정리 실패 저장물을 컬렉션에 남긴 채 다시 정리하는 작업인가. 실행할 때의 저장물로 본다. */
    private fun ProcessingJob.keepsCollection(item: SavedItem) =
        reason == JobReason.RETRY && item.keepsCollectionOnRetry()

    /** 카테고리만 다시 고르는 자동 분류 작업(재분류 · 메모 자동 분류)인가. 오류로 끝나면 기타가 된다. */
    private fun ProcessingJob.classifies() = reason.isAutoClassify

    private fun failReasonOf(failure: JobFailure): ItemFailReason = when (failure.errorCode) {
        LlmError.LLM_LIMIT_EXCEEDED.name -> ItemFailReason.DAILY_LIMIT
        else -> ItemFailReason.TEMPORARY
    }

    companion object {
        private val log = LoggerFactory.getLogger(AnalyzeJobHandler::class.java)

        /** 다시 해도 원문에 접근할 수 없는 링크의 오류. 정리 실패로 보지 않는다. */
        private val ACCESS_DENIED_ERRORS = setOf(LinkError.LINK_NOT_FOUND, LinkError.LINK_BLOCKED)

        /** LLM 을 부르지 않은 결과의 프롬프트 버전. */
        const val NO_LLM_VERSION = "none"
    }
}
