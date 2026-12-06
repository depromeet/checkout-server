package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.job.JobFailure
import com.depromeet.checkout.core.job.JobHandler
import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobResult
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.job.ProcessingJobRepository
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
 * 처음 정리 · 다시 정리(INITIAL · RETRY)만 저장물의 화면 상태를 바꾼다. 정리 완료(DONE)는 벡터를 저장할 때 바꾼다([EmbedJobHandler]).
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
        val memberId = itemRepository.findById(job.savedItemId)?.memberId
        if (memberId != null && !consentService.canSendToExternalAi(memberId)) return
        itemRepository.updateProcessStatus(job.savedItemId, ProcessStatus.PROCESSING, null, clock.instant())
    }

    override fun handle(job: ProcessingJob): JobResult {
        val item = itemRepository.findById(job.savedItemId)?.takeIf { it.deletedAt == null }
            ?: throw JobFailure(ERROR_ITEM_DELETED, retryable = false)

        if (job.reason == JobReason.CATEGORY_CHANGED) {
            checkReclassifyConsent(job, consentService.canSendToExternalAiSince(item.memberId, job.createdAt))
            checkReclassifyTimeLimit(job)
        } else if (!consentService.canSendToExternalAi(item.memberId)) {
            log.info("외부 AI 로 보낼 수 없는 회원이라 분석을 건너뛴다: jobId={}, savedItemId={}", job.id, item.id)
            return pauseIfWithdrawn(job)
        }
        // 시작할 때 철회 상태라 정리 중으로 바꾸지 않았는데 그사이 다시 동의했으면 여기서 맞춘다.
        // 정리 완료는 이어지는 벡터 작업이 정리 중인 저장물에만 하고, 다시 동의할 때의 이어 가기는 이 작업이 실행 중이라 넣지 못한다.
        if (job.changesScreenStatus() && item.processStatus != ProcessStatus.PROCESSING) {
            itemRepository.updateProcessStatus(item.id!!, ProcessStatus.PROCESSING, null, clock.instant())
        }
        // 재분류 중에 카테고리를 직접 고르면 고른 값을 따르고 재분류 결과는 버린다(PRD PROCESS-02). 결과를 저장할 때 version 이
        // 어긋나 다시 실행되는 때도 여기서 끝난다.
        if (job.reason == JobReason.CATEGORY_CHANGED && !item.canReclassify()) {
            log.info("재분류할 저장물이 아니게 되어 건너뛴다: jobId={}, savedItemId={}", job.id, item.id)
            return JobResult.NOTHING
        }

        val fetched = fetch(item)
        val analysis = analyze(job, item, fetched)
        // 사용자가 고른 카테고리는 덮지 않는다. 분석기를 부르지 않았으면(카테고리를 못 찾음) 지금 카테고리를 그대로 둔다.
        val found = analysis?.takeIf { item.categorySource != CategorySource.USER }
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
            if (job.reason == JobReason.CATEGORY_CHANGED) {
                // 분석하는 동안 철회했거나 5분이 지났으면 결과를 버린다. 회원 행은 잠그지 않는다. 이 트랜잭션은 작업 행을 먼저 바꿨고
                // S-9 는 회원 행을 잠근 뒤 작업 행을 바꿔, 잠그면 서로 기다릴 수 있다. 저장과 같은 순간 커밋된 철회는 놓칠 수 있다.
                checkReclassifyConsent(job, consentService.canSendToExternalAiSince(item.memberId, job.createdAt))
                checkReclassifyTimeLimit(job)
            }
            if (itemRepository.saveAnalysisResult(item.id!!, item.version, result, now) == 0) {
                if (itemRepository.findById(item.id)?.deletedAt != null) {
                    throw JobFailure(ERROR_ITEM_DELETED, retryable = false)
                }
                // 사용자 값(직접 고른 카테고리, 메모)을 지키며 다시 반영하는 것은 #32 에서 한다. 지금은 다시 실행해 새로 읽는다.
                throw JobFailure(ERROR_VERSION_CONFLICT, retryable = true)
            }
            itemRepository.replaceKeywords(item.id, keywords, now)
            jobRepository.create(ProcessingJob.create(item.id, JobType.EMBED, job.reason, now))?.id
        }
    }

    override fun onFailed(job: ProcessingJob, failure: JobFailure) {
        if (!job.changesScreenStatus() || failure.errorCode == ERROR_ITEM_DELETED) return
        itemRepository.updateProcessStatus(
            job.savedItemId,
            ProcessStatus.FAILED,
            failReasonOf(failure),
            clock.instant(),
        )
    }

    private fun fetch(item: SavedItem): FetchedLink {
        val fetched = try {
            fetcher.fetch(item.originalUrl)
        } catch (e: AppException) {
            val code = e.errorCode as? LinkError ?: throw e
            throw JobFailure(code.name, retryable = code in RETRYABLE_LINK, cause = e)
        }
        if (fetched.miss == FetchMiss.BLOCKED) throw JobFailure(LinkError.LINK_BLOCKED.name, retryable = false)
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
     * 재분류는 요청한 뒤 한 번이라도 외부 AI 로 보낼 수 없게 됐으면([consented] 가 거짓) 결과 없이 끝나고, 다시 동의해도 이어 가지 않는다
     * (spec `be/api-collection.md` S-9). 상세가 결과 없음으로 보도록 이 코드의 실패로 남긴다. 5분보다 먼저 본다.
     */
    private fun checkReclassifyConsent(job: ProcessingJob, consented: Boolean) {
        if (consented) return
        log.info("재분류를 요청한 뒤 외부 AI 로 보낼 수 없게 되어 결과 없이 끝낸다: jobId={}, savedItemId={}", job.id, job.savedItemId)
        throw JobFailure(ERROR_RECLASSIFY_WITHDRAWN, retryable = false)
    }

    /** 요청하고 5분이 지난 재분류는 끝난 것이다. 분석하지 않고, 늦게 나온 결과는 버린다(spec `be/api-collection.md` S-9). */
    private fun checkReclassifyTimeLimit(job: ProcessingJob) {
        if (job.reason == JobReason.CATEGORY_CHANGED && ReclassifyTimeLimit.isOver(job.createdAt, clock.instant())) {
            throw JobFailure(ERROR_RECLASSIFY_TIME_LIMIT, retryable = false)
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

    private fun ProcessingJob.changesScreenStatus() = reason == JobReason.INITIAL || reason == JobReason.RETRY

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

        /** 요청하고 [ReclassifyTimeLimit.LIMIT] 이 지난 재분류 작업. 분류 중 오류다. */
        const val ERROR_RECLASSIFY_TIME_LIMIT = "RECLASSIFY_TIME_LIMIT"

        /** LLM 을 부르지 않은 결과의 프롬프트 버전. */
        const val NO_LLM_VERSION = "none"

        private val RETRYABLE_LINK = setOf(LinkError.LINK_RATE_LIMITED, LinkError.LINK_UNAVAILABLE)
    }
}
