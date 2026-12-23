package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.job.JobFailure
import com.depromeet.checkout.core.job.JobHandler
import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobResult
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.job.ProcessingJobRepository
import com.depromeet.checkout.core.link.FetchMiss
import com.depromeet.checkout.core.link.FetchedLink
import com.depromeet.checkout.core.link.LinkContentFetcher
import com.depromeet.checkout.core.link.LinkError
import com.depromeet.checkout.core.llm.LlmError
import com.depromeet.checkout.core.member.MemberConsentService
import org.slf4j.LoggerFactory
import java.time.Clock

/**
 * ANALYZE 작업: 링크 수집 → LLM 분석 → 결과 · 주제어 저장과 EMBED 작업 등록. 외부 호출은 [handle] 에서 트랜잭션 밖으로 하고,
 * 저장은 [JobResult] 로 돌려줘 작업 완료와 한 트랜잭션에서 한다.
 *
 * 재분류(CATEGORY_CHANGED)는 실행할 때 저장물이 아직 재분류 대상([SavedItem.canReclassify])일 때만 분석한다. 요청하고 5분이 지났으면
 * 분석하지 않고 결과도 저장하지 않는다([ReclassifyTimeLimit]). 요청한 뒤 외부 AI 전송 동의를 철회한 적이 있으면 결과 없이 끝낸다
 * ([ERROR_RECLASSIFY_WITHDRAWN]). 둘 다 실행할 때와 결과를 저장하기 전에 보고, 철회를 먼저 본다.
 *
 * 메모 자동 분류(MEMO_CLASSIFY)는 링크를 다시 받지 않고 메모로만 카테고리를 골라 카테고리만 저장한다. 5분 제한 · 철회는 재분류와 같다.
 * 실행할 때 저장물이 아직 메모 자동 분류 대상([SavedItem.startsMemoClassify])일 때만 분석한다(직접 골랐거나 메모를 지웠으면 결과 없이 끝난다).
 *
 * 처음 정리 · 다시 정리(INITIAL · RETRY)만 저장물의 화면 상태를 바꾼다. 정리 완료(DONE)는 벡터를 저장할 때 바꾼다([EmbedJobHandler]).
 *
 * 카테고리가 있는 정리 실패 저장물의 다시 정리([SavedItem.keepsCollectionOnRetry], 실행할 때의 저장물로 본다)는 정리 중으로 바꾸지 않고
 * 카테고리(출처 · 카테고리 정보 포함)를 그대로 둔 채 원문 결과만 저장한다. 실패하면 정리 실패 그대로 실패 원인만 바꾼다. 요청한 뒤 외부 AI 전송
 * 동의를 철회한 적이 있으면 결과 없이 끝내고([ERROR_RETRY_WITHDRAWN]) 다시 동의해도 이어 가지 않는다. 철회는 실행할 때와 결과를
 * 저장하기 전에 본다(spec `be/api-import.md` I-3, PRD COMMON-03).
 *
 * 외부 AI 로 보낼 수 없는 회원([MemberConsentService.canSendToExternalAi])이면 수집 · 분석 없이 작업만 끝낸다. 시작할 때 정리 중으로
 * 바꾸지 않고, 시작한 뒤 철회했으면 작업을 끝낼 때 정리 전(PENDING)으로 되돌린다. 정리 실패로는 바꾸지 않는다.
 * 작업을 끝낼 때 그사이 다시 동의했으면 정리 작업을 다시 넣는다([pauseForExternalAiWithdrawal]).
 */
class AnalyzeJobHandler(
    private val itemRepository: SavedItemRepository,
    private val jobRepository: ProcessingJobRepository,
    private val fetcher: LinkContentFetcher,
    private val analyzer: ItemAnalyzer,
    private val consentService: MemberConsentService,
    private val clock: Clock,
) : JobHandler {
    override val jobType = JobType.ANALYZE

    override fun onStart(job: ProcessingJob) {
        if (!job.changesScreenStatus()) return
        val item = itemRepository.findById(job.savedItemId)
        if (item != null && job.keepsCollection(item)) return
        val memberId = item?.memberId
        if (memberId != null && !consentService.canSendToExternalAi(memberId)) return
        itemRepository.startProcessing(job.savedItemId, clock.instant())
    }

    override fun handle(job: ProcessingJob): JobResult {
        val item = itemRepository.findById(job.savedItemId)?.takeIf { it.deletedAt == null }
            ?: throw JobFailure(ERROR_ITEM_DELETED, retryable = false)

        // 메모를 지워 재료가 없으면 시간 초과 · 철회보다 먼저 미분류로 끝낸다(spec `be/api-collection.md` S-9 '분류하는 동안 메모를 지워').
        if (job.reason == JobReason.MEMO_CLASSIFY && !item.startsMemoClassify(item.memo)) {
            log.info("메모 자동 분류할 저장물이 아니게 되어 건너뛴다: jobId={}, savedItemId={}", job.id, item.id)
            return JobResult.NOTHING
        }
        val keepsCollection = job.keepsCollection(item)
        if (job.classifies()) {
            checkReclassify(job, item.memberId)
        } else if (keepsCollection) {
            checkRetryConsent(job, item.memberId)
        } else if (!consentService.canSendToExternalAi(item.memberId)) {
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
        if (job.reason == JobReason.MEMO_CLASSIFY) return classifyByMemo(job, item)

        val fetched = fetch(job, item)
        val analysis = analyze(job, item, fetched)
        // 사용자가 고른 카테고리는 덮지 않는다. 분석기를 부르지 않았으면(카테고리를 못 찾음) 지금 카테고리를 그대로 둔다.
        // 컬렉션에 남긴 다시 정리는 AI 가 고른 카테고리(메모 자동 분류 · 기타)도 그대로 둔다.
        val found = analysis?.takeIf { item.categorySource != CategorySource.USER && !keepsCollection }
        val result = AnalysisResult(
            title = (fetched.title ?: item.title)?.take(SavedItem.TITLE_MAX),
            ogImageUrl = fetched.ogImageUrl?.takeIf { it.length <= SavedItem.OG_IMAGE_URL_MAX } ?: item.ogImageUrl,
            platform = fetched.platform,
            collectLevel = fetched.collectLevel,
            category = found?.category ?: item.category,
            categorySource = if (found != null) CategorySource.AI else item.categorySource,
            summary = analysis?.summary,
            categoryData = if (found != null) found.categoryData else item.categoryData,
            promptVersion = analysis?.promptVersion ?: NO_LLM_VERSION,
        )
        val keywords =
            analysis?.keywords.orEmpty().map { it.take(SavedItemKeyword.KEYWORD_MAX) }.filter { it.isNotBlank() }

        return JobResult {
            val now = clock.instant()
            if (job.classifies()) {
                // 분석하는 동안 철회했거나 5분이 지났으면 결과를 버린다. 회원 행은 잠그지 않는다. 이 트랜잭션은 작업 행을 먼저 바꿨고
                // S-9 는 회원 행을 잠근 뒤 작업 행을 바꿔, 잠그면 서로 기다릴 수 있다. 저장과 같은 순간 커밋된 철회는 놓칠 수 있다.
                checkReclassify(job, item.memberId)
            } else if (keepsCollection) {
                // 분석하는 동안 철회했으면 결과를 버린다. 회원 행을 잠그지 않는 이유는 재분류와 같다.
                checkRetryConsent(job, item.memberId)
            }
            if (itemRepository.saveAnalysisResult(item.id!!, item.version, result, now) == 0) {
                if (itemRepository.findById(item.id)?.deletedAt != null) {
                    throw JobFailure(ERROR_ITEM_DELETED, retryable = false)
                }
                // 버전이 어긋나면 다시 실행해 새로 읽는다. 사용자 값(직접 고른 카테고리, 메모)은 덮지 않는다.
                throw JobFailure(ERROR_VERSION_CONFLICT, retryable = true)
            }
            itemRepository.replaceKeywords(item.id, keywords, now)
            jobRepository.create(ProcessingJob.create(item.id, JobType.EMBED, job.reason, now))?.id
        }
    }

    /**
     * 처음 정리 · 다시 정리가 실패로 끝나면 저장물을 정리 실패로 바꾼다. 메모가 있고 카테고리가 없으면([SavedItem.classifiesMemoOnFailure])
     * 그 전에 메모 자동 분류 작업과 메모 벡터 작업을 만들고 돌려준다(PRD PROCESS-02, spec `be/api-import.md` 2절). 카드가 처음 정리 실패로
     * 보일 때 이미 분류 중이게 하려고 먼저 만든다. 서비스가 바로 발행한다. 재발행(10분)에 맡기면 분류 5분 제한에 걸린다.
     * 두 작업은 따로 만들어 하나를 만들다 실패해도 다른 하나는 돌려준다. 작업을 만들다 실패해도 정리 실패로는 바꾼다.
     */
    override fun onFailed(job: ProcessingJob, failure: JobFailure): List<Long> {
        if (failure.errorCode == ERROR_ITEM_DELETED || failure.errorCode == ERROR_RETRY_WITHDRAWN) return emptyList()
        if (job.classifies()) {
            fallBackToEtc(job, failure)
            return emptyList()
        }
        if (!job.changesScreenStatus()) return emptyList()
        try {
            return startMemoClassify(job)
        } finally {
            itemRepository.updateProcessStatus(
                job.savedItemId,
                ProcessStatus.FAILED,
                failReasonOf(failure),
                clock.instant(),
            )
        }
    }

    /** 정리 실패 직후 메모 자동 분류 작업과 메모 벡터 작업을 만든다. 메모 벡터 작업은 메모를 고칠 때와 같다([ItemWriteService.changeMemo]). */
    private fun startMemoClassify(job: ProcessingJob): List<Long> {
        val item = itemRepository.findById(job.savedItemId)
        if (item == null || item.deletedAt != null || !item.classifiesMemoOnFailure()) return emptyList()
        val now = clock.instant()
        return listOfNotNull(
            createNextJob(job, ProcessingJob.create(item.id!!, JobType.ANALYZE, JobReason.MEMO_CLASSIFY, now)),
            createNextJob(job, ProcessingJob.create(item.id, JobType.EMBED, JobReason.MEMO_CHANGED, now)),
        )
    }

    /** 실패 직후 이어지는 작업을 만든다. 만들지 못하면 남기고 null 이다. 다른 작업은 그대로 만들고 발행한다. */
    private fun createNextJob(job: ProcessingJob, next: ProcessingJob): Long? = try {
        jobRepository.create(next)?.id
    } catch (e: Exception) {
        val cause = e.javaClass.simpleName
        if (next.jobType == JobType.ANALYZE) {
            log.warn(
                "정리 실패 직후 메모 자동 분류 작업을 만들지 못했다: jobId={}, savedItemId={}, cause={}",
                job.id,
                job.savedItemId,
                cause,
            )
        } else {
            log.warn("정리 실패 직후 메모 벡터 작업을 만들지 못했다: jobId={}, savedItemId={}, cause={}", job.id, job.savedItemId, cause)
        }
        null
    }

    /**
     * 메모로만 카테고리를 고르고 카테고리만 저장한다. 제목 · 요약 · 주제어 · 처리 상태 · 실패 원인은 그대로 둔다. 메모가 없으면 분석하지 않고 미분류로 끝난다.
     * 메모가 바뀌면 새 작업이 이 작업을 끝내므로([ItemWriteService.changeMemo]) 저장할 때 version 이 어긋나면 다시 실행해 새로 읽는다.
     */
    private fun classifyByMemo(job: ProcessingJob, item: SavedItem): JobResult {
        val request = AnalysisRequest(
            memberId = item.memberId,
            processingJobId = job.id!!,
            url = item.originalUrl,
            title = null,
            author = null,
            description = null,
            body = null,
            memo = item.memo,
        )
        val analysis = try {
            analyzer.analyze(request)
        } catch (e: AppException) {
            val code = e.errorCode as? LlmError ?: throw e
            throw JobFailure(code.name, retryable = code != LlmError.LLM_LIMIT_EXCEEDED, cause = e)
        }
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
            if (itemRepository.saveAnalysisResult(item.id!!, item.version, result, clock.instant()) == 0) {
                if (itemRepository.findById(item.id)?.deletedAt != null) {
                    throw JobFailure(ERROR_ITEM_DELETED, retryable = false)
                }
                throw JobFailure(ERROR_VERSION_CONFLICT, retryable = true)
            }
            null
        }
    }

    /**
     * 링크를 받는다. 수집기의 상세(상태 코드 · 오류 종류)는 작업 실패 상세로 넘겨 작업 기록에 남긴다. 상세에는 주소가 없다.
     * 비공개(BLOCKED)는 실패로 끝내고, 그 밖의 누락은 본문 없이 진행하되 사유를 남긴다. 주소 · 호스트는 남기지 않는다.
     */
    private fun fetch(job: ProcessingJob, item: SavedItem): FetchedLink {
        val fetched = try {
            fetcher.fetch(item.originalUrl)
        } catch (e: AppException) {
            val code = e.errorCode as? LinkError ?: throw e
            throw JobFailure(code.name, retryable = code in RETRYABLE_LINK, detail = e.detail, cause = e)
        }
        val miss = fetched.miss ?: return fetched
        if (miss == FetchMiss.BLOCKED) throw JobFailure(LinkError.LINK_BLOCKED.name, retryable = false)
        log.info("링크 내용을 받지 못해 본문 없이 진행한다: jobId={}, savedItemId={}, miss={}", job.id, item.id, miss)
        return fetched
    }

    /**
     * 수집한 텍스트가 없으면 메모로만 분석하고 요약은 비운다. 메모도 없으면 LLM 을 부르지 않고 null 이다.
     * 그러면 카테고리를 정할 재료가 없어 미분류로 둔다(spec `be/api-collection.md` S-3 `reclassify`, '링크만'은 미분류).
     */
    private fun analyze(job: ProcessingJob, item: SavedItem, fetched: FetchedLink): ItemAnalysis? {
        val hasText =
            fetched.miss == null && listOf(fetched.title, fetched.description, fetched.body).any { !it.isNullOrBlank() }
        if (!hasText && item.memo.isNullOrBlank()) return null
        val request = AnalysisRequest(
            memberId = item.memberId,
            processingJobId = job.id!!,
            url = fetched.finalUrl,
            title = fetched.title.takeIf { hasText },
            author = fetched.author.takeIf { hasText },
            description = fetched.description.takeIf { hasText },
            body = fetched.body.takeIf { hasText },
            memo = item.memo,
        )
        val analysis = try {
            analyzer.analyze(request)
        } catch (e: AppException) {
            val code = e.errorCode as? LlmError ?: throw e
            throw JobFailure(code.name, retryable = code != LlmError.LLM_LIMIT_EXCEEDED, cause = e)
        }
        return if (hasText) analysis else analysis.copy(summary = null)
    }

    /**
     * 재분류가 끝났는지 본다. 요청부터 끝날 때까지 철회했으면 결과 없이([ERROR_RECLASSIFY_WITHDRAWN], 다시 동의해도 이어 가지 않는다),
     * 요청하고 5분이 지났으면 시간 초과([ERROR_RECLASSIFY_TIME_LIMIT])로 끝난다(spec `be/api-collection.md` S-9). 철회를 먼저 보고,
     * 5분이 지난 뒤의 철회는 보지 않는다([ReclassifyTimeLimit.endsByWithdrawal]). 상세가 결과를 나누도록 실패 코드로 남긴다.
     */
    private fun checkReclassify(job: ProcessingJob, memberId: Long) {
        val now = clock.instant()
        val until = ReclassifyTimeLimit.consentUntil(job.createdAt, now)
        if (!consentService.keptAiTransferConsent(memberId, job.createdAt, until)) {
            log.info("재분류를 요청한 뒤 철회해 결과 없이 끝낸다: jobId={}, savedItemId={}", job.id, job.savedItemId)
            throw JobFailure(ERROR_RECLASSIFY_WITHDRAWN, retryable = false)
        }
        if (until != null) throw JobFailure(ERROR_RECLASSIFY_TIME_LIMIT, retryable = false)
    }

    /**
     * 컬렉션에 남긴 다시 정리를 요청한 뒤 지금까지 외부 AI 전송 동의를 줄곧 유지했는지 본다. 철회한 적이 있으면 다시 동의했어도
     * 결과 없이 끝낸다([ERROR_RETRY_WITHDRAWN]). 상세의 다시 정리 중([RetryProgress])과 같은 기준이다.
     */
    private fun checkRetryConsent(job: ProcessingJob, memberId: Long) {
        if (!consentService.keptAiTransferConsent(memberId, job.createdAt, null)) {
            log.info("다시 정리를 요청한 뒤 철회해 결과 없이 끝낸다: jobId={}, savedItemId={}", job.id, job.savedItemId)
            throw JobFailure(ERROR_RETRY_WITHDRAWN, retryable = false)
        }
    }

    /** 처음 정리 · 다시 정리만 정리 전으로 두거나 다시 넣는다([pauseForExternalAiWithdrawal]). 메모 수정 정리 작업은 작업만 끝낸다. */
    private fun pauseIfWithdrawn(job: ProcessingJob): JobResult {
        if (!job.changesScreenStatus()) return JobResult.NOTHING
        return JobResult {
            pauseForExternalAiWithdrawal(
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
     * 동의 철회로 결과 없이 끝났거나 새 메모로 다시 분류하려고 끝낸 작업이면 그대로 둔다. 그사이 카테고리를 직접 골랐으면 저장소 조건에서 걸러진다.
     */
    private fun fallBackToEtc(job: ProcessingJob, failure: JobFailure) {
        if (failure.errorCode == ERROR_RECLASSIFY_WITHDRAWN ||
            failure.errorCode == ERROR_MEMO_CLASSIFY_SUPERSEDED
        ) {
            return
        }
        val item = itemRepository.findById(job.savedItemId) ?: return
        if (item.deletedAt != null || !item.isAutoClassifyTarget()) return
        // 실패를 기록한 뒤 후처리 전에 새 분류 작업이 생겼으면 그 작업이 결과를 정한다. 앞 작업의 실패로 새 결과를 덮지 않는다.
        if (jobRepository.findLatestAnalyze(item.id!!)?.id != job.id) return
        // 요청부터 실패까지(5분을 넘었으면 5분까지) 철회했으면 다른 오류로 실패했어도 결과 없이 끝난 것이다([ReclassifyProgress] 와 같은 기준).
        val failedAt = minOf(clock.instant(), job.createdAt.plus(ReclassifyTimeLimit.LIMIT))
        if (!consentService.keptAiTransferConsent(item.memberId, job.createdAt, failedAt)) return
        // 메모를 지워 재료가 없어진 메모 자동 분류는 오류가 아니라 미분류로 끝난 것이다([ReclassifyProgress] 의 못 찾음).
        if (job.reason == JobReason.MEMO_CLASSIFY && !item.startsMemoClassify(item.memo)) return
        itemRepository.fallBackToEtc(job.savedItemId, clock.instant())
        log.info(
            "자동 분류가 오류로 끝나 기타로 둔다: jobId={}, savedItemId={}, code={}",
            job.id,
            job.savedItemId,
            failure.errorCode,
        )
    }

    private fun ProcessingJob.changesScreenStatus() = reason == JobReason.INITIAL || reason == JobReason.RETRY

    /** 카테고리가 있는 정리 실패 저장물을 컬렉션에 남긴 채 다시 정리하는 작업인가. 실행할 때의 저장물로 본다. */
    private fun ProcessingJob.keepsCollection(item: SavedItem) =
        reason == JobReason.RETRY && item.keepsCollectionOnRetry()

    /** 카테고리만 다시 고르는 자동 분류 작업(재분류 · 메모 자동 분류)인가. 오류로 끝나면 기타가 된다. */
    private fun ProcessingJob.classifies() = reason in ReclassifyTimeLimit.CLASSIFY_REASONS

    private fun failReasonOf(failure: JobFailure): ItemFailReason = when (failure.errorCode) {
        LinkError.LINK_NOT_FOUND.name, LinkError.LINK_BLOCKED.name -> ItemFailReason.ACCESS_DENIED
        LlmError.LLM_LIMIT_EXCEEDED.name -> ItemFailReason.DAILY_LIMIT
        else -> ItemFailReason.TEMPORARY
    }

    companion object {
        private val log = LoggerFactory.getLogger(AnalyzeJobHandler::class.java)

        const val ERROR_ITEM_DELETED = "ITEM_DELETED"
        const val ERROR_VERSION_CONFLICT = "ITEM_VERSION_CONFLICT"

        /** 외부 AI 로 보낼 수 없는 회원의 재분류 작업. 결과 없이 끝난다(spec `be/api-collection.md` S-9). */
        const val ERROR_RECLASSIFY_WITHDRAWN = "RECLASSIFY_WITHDRAWN"

        /** 메모를 다시 고쳤거나(S-6) 다시 정리를 받아(I-3) 끝낸 메모 자동 분류 작업. 결과 없이 끝난 것이고 오류가 아니다. */
        const val ERROR_MEMO_CLASSIFY_SUPERSEDED = "MEMO_CLASSIFY_SUPERSEDED"

        /**
         * 카테고리가 있는 정리 실패 저장물의 다시 정리를 요청한 뒤 외부 AI 전송 동의를 철회해 결과 없이 끝낸 정리 · 벡터 작업.
         * 저장물은 정리 실패 그대로 두고 다시 동의해도 이어 가지 않는다(PRD COMMON-03).
         */
        const val ERROR_RETRY_WITHDRAWN = "RETRY_WITHDRAWN"

        /** 요청하고 [ReclassifyTimeLimit.LIMIT] 이 지난 자동 분류 작업. 분류 중 오류다. */
        const val ERROR_RECLASSIFY_TIME_LIMIT = "RECLASSIFY_TIME_LIMIT"

        /** 처음 정리 · 다시 정리를 요청하고 [ProcessingDeadline] 이 지나 정리 5분 마감 예약 작업이 끝낸 작업. */
        const val ERROR_PROCESSING_TIME_LIMIT = "PROCESSING_TIME_LIMIT"

        /** LLM 을 부르지 않은 결과의 프롬프트 버전. */
        const val NO_LLM_VERSION = "none"

        private val RETRYABLE_LINK = setOf(LinkError.LINK_RATE_LIMITED, LinkError.LINK_UNAVAILABLE)
    }
}
