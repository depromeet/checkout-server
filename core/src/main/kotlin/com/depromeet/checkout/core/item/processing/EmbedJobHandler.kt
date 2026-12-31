package com.depromeet.checkout.core.item.processing

import com.depromeet.checkout.core.item.ItemFailReason
import com.depromeet.checkout.core.item.ItemJobError
import com.depromeet.checkout.core.item.ProcessStatus
import com.depromeet.checkout.core.item.ProcessingDeadline
import com.depromeet.checkout.core.item.SavedItem
import com.depromeet.checkout.core.item.SavedItemEmbedding
import com.depromeet.checkout.core.item.SavedItemRepository
import com.depromeet.checkout.core.item.checkRetryConsent
import com.depromeet.checkout.core.item.llmErrorAsJobFailure
import com.depromeet.checkout.core.job.JobFailure
import com.depromeet.checkout.core.job.JobHandler
import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobResult
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.job.ProcessingJobRepository
import com.depromeet.checkout.core.llm.EmbeddingRequest
import com.depromeet.checkout.core.llm.EmbeddingTask
import com.depromeet.checkout.core.llm.LlmError
import com.depromeet.checkout.core.llm.LlmService
import com.depromeet.checkout.core.member.MemberConsentService
import org.slf4j.LoggerFactory
import java.time.Clock

/**
 * EMBED 작업: 실행할 때의 저장물로 검색 벡터를 만들어 저장한다. 벡터는 제목 + 요약 + 주제어 + 메모로 만들고,
 * 요약도 메모도 없으면 만들지 않는다. 만드는 동안 요약 · 메모가 바뀌었으면 저장하지 않는다. 결과를 저장할 때 요약도 메모도 없는 저장물이면 예전 벡터(지운 메모로 만든 것)를 지운다.
 *
 * 정리 중인 저장물은 벡터를 저장하는 트랜잭션에서 정리 완료로 바꾸고, 벡터를 끝내 만들지 못하면 정리 실패로 바꾼다([embedFinishesProcessing]).
 * 정리 실패로 끝날 때 메모로 분류할 저장물이면([SavedItem.classifiesMemoOnFailure]) 메모 자동 분류를 시작한다.
 * 벡터를 만들 재료가 없으면 벡터 없이 완료가 된다. 정리 중이 아닌 저장물(메모 변경 등)의 화면 상태는 바꾸지 않는다.
 *
 * 외부 AI 로 보낼 수 없는 회원([MemberConsentService.isAiTransferAllowed])이면 임베딩 호출 없이 작업만 끝낸다. 처음 정리 중이던 저장물은
 * 정리 전(PENDING)으로 되돌리고, 그사이 다시 동의했으면 벡터 작업을 같은 사유로 다시 넣는다([pauseForAiTransferWithdrawal]).
 * 정리가 끝난 저장물(메모 변경 등)은 그대로 둔다. 이때도 요약도 메모도 없는 저장물의 벡터는 지운다(외부 호출이 없는 일이다).
 *
 * 카테고리가 있는 정리 실패 저장물의 다시 정리 벡터 작업은 요청한 뒤 외부 AI 전송 동의를 철회한 적이 있으면 결과 없이 끝내고
 * ([ItemJobError.RETRY_WITHDRAWN]) 다시 동의해도 이어 가지 않는다. 실행할 때와 결과를 저장하기 전에 본다(`RetryProgress`).
 *
 * 정리 실패 저장물은 다시 정리를 요청하고 5분 마감([ProcessingDeadline])이 지났으면 정리 완료로 바꾸지 않고(벡터는 저장한다), 성공하든
 * 실패하든 정리 실패(일시적 오류)로 끝낸다. 마감 예약 작업보다 이 작업이 먼저 끝나면 예약 작업은 진행 중인 작업이 없어 이 저장물을 다시 보지
 * 않기 때문이다. 정리 중인 저장물은 마감 예약 작업이 끝낸다.
 */
class EmbedJobHandler(
    private val itemRepository: SavedItemRepository,
    private val jobRepository: ProcessingJobRepository,
    private val llmService: LlmService,
    private val consentService: MemberConsentService,
    private val deadline: ProcessingDeadline,
    private val clock: Clock,
) : JobHandler {
    override val jobType = JobType.EMBED

    override fun handle(job: ProcessingJob): JobResult {
        val item = itemRepository.findById(job.savedItemId)?.takeIf { it.deletedAt == null }
            ?: throw JobFailure(ItemJobError.ITEM_DELETED)
        val keepsCollection = job.reason == JobReason.RETRY && item.keepsCollectionOnRetry()
        if (keepsCollection) consentService.checkRetryConsent(job, item.memberId, log)
        if (!consentService.isAiTransferAllowed(item.memberId)) {
            log.info("외부 AI 로 보낼 수 없는 회원이라 벡터 만들기를 건너뛴다: jobId={}, savedItemId={}", job.id, item.id)
            return JobResult {
                deleteEmbeddingIfNoContent(job.savedItemId)
                pauseForAiTransferWithdrawal(job, itemRepository, jobRepository, consentService, clock.instant())
            }
        }
        val text = documentText(item, itemRepository.findKeywords(item.id!!).map { it.keyword })

        val embedding = text?.let { embed(job, item, it) }
        return JobResult {
            val now = clock.instant()
            if (keepsCollection) consentService.checkRetryConsent(job, item.memberId, log)
            // 벡터를 만드는 동안 메모가 지워졌을 수 있어, 저장할지 지울지는 지금의 저장물로 정한다. 행을 잠가, 읽고 저장하는 사이에
            // 메모가 지워지고 그 벡터 작업이 먼저 끝나 지운 메모의 벡터가 뒤늦게 저장되는 일을 막는다.
            val current = itemRepository.findByIdLocked(item.id)?.takeIf { it.deletedAt == null }
                ?: throw JobFailure(ItemJobError.ITEM_DELETED)
            // 벡터를 만든 요약 · 메모가 그사이 바뀌었으면 저장도 정리 마무리도 하지 않는다. 그 변경이 만든 벡터 작업이 맡는다.
            // 버전으로 비교하지 않는다. 카테고리 직접 고르기는 version 을 올리지만 벡터 작업을 만들지 않는다.
            val stale = hasContent(current) && (current.summary != item.summary || current.memo != item.memo)
            if (!hasContent(current)) {
                itemRepository.deleteEmbeddingUpTo(item.id, current.version)
            } else if (!stale) {
                embedding?.let { itemRepository.saveEmbedding(it) }
            }
            if (!stale && embedFinishesProcessing(job, current, jobRepository) && keptRetryConsent(current)) {
                if (retryOverDeadline(job, current)) {
                    // 마감 예약 작업보다 먼저 끝났다. 진행 중인 작업이 없어지면 예약 작업이 다시 보지 않아 여기서 일시적 오류로 끝낸다.
                    itemRepository.failByDeadline(item.id, now)
                    // 메모가 든 벡터는 위에서 저장했으므로 메모 벡터 작업 없이 메모 자동 분류만 이어서 한다.
                    if (current.classifiesMemoOnFailure()) {
                        val classify = ProcessingJob.create(item.id, JobType.ANALYZE, JobReason.MEMO_CLASSIFY, now)
                        return@JobResult jobRepository.create(classify)?.id
                    }
                } else {
                    itemRepository.updateProcessStatus(item.id, ProcessStatus.DONE, null, now)
                }
            }
            null
        }
    }

    /**
     * 정리를 마무리할 벡터 작업이 끝내 실패하면 정리 실패로 끝낸다. 그대로 두면 정리 중에서 멈추기 때문이다. 정리 작업의 실패와 같이
     * 메모 자동 분류를 시작한다([failAndClassifyMemo]).
     */
    override fun onFailed(job: ProcessingJob, failure: JobFailure): List<Long> {
        if (failure.errorCode == ItemJobError.ITEM_DELETED.name ||
            failure.errorCode == ItemJobError.RETRY_WITHDRAWN.name
        ) {
            return emptyList()
        }
        val item = itemRepository.findById(job.savedItemId) ?: return emptyList()
        if (!embedFinishesProcessing(job, item, jobRepository) || !keptRetryConsent(item)) return emptyList()
        // 5분 마감이 지난 다시 정리는 실패 원인과 상관없이 일시적 오류다.
        val reason = if (failure.errorCode == LlmError.LLM_LIMIT_EXCEEDED.name && !retryOverDeadline(job, item)) {
            ItemFailReason.DAILY_LIMIT
        } else {
            ItemFailReason.TEMPORARY
        }
        return failAndClassifyMemo(job, reason, itemRepository, jobRepository, clock.instant(), log)
    }

    /**
     * 정리 실패 저장물의 다시 정리가 5분 마감을 넘겼는가. 요청 시각은 정리 상태 카드의 `requestedAt` 과 같다. 마감 예약 작업이 쓰는
     * `RetryProgress.requestedAt` 은 벡터 작업이 진행 중이어야 값이 있는데, 여기서는 이 작업이 이미 끝난 상태라 쓰지 못한다. 요청부터 동의를 유지했는지는
     * [keptRetryConsent] 가 먼저 보므로 멈춘 동안은 없다. 메모 변경 · 재분류의 벡터 작업은 마감 전에 만들어진 것(다시 정리를 넘겨받은 것)만
     * 마감을 따른다. 마감 뒤에 메모를 고쳐 만든 벡터 작업은 새 요청이라, 다시 정리의 벡터가 실패한 저장물을 정리 완료로 되살린다
     * (메모 자동 분류가 시작되지 않았을 때만이다, [embedFinishesProcessing]).
     */
    private fun retryOverDeadline(job: ProcessingJob, item: SavedItem): Boolean {
        if (item.processStatus != ProcessStatus.FAILED) return false
        val requestedAt = jobRepository.findLatestAnalyzeCreatedAt(listOf(item.id!!))[item.id] ?: return false
        if (!deadline.isOver(requestedAt, clock.instant())) return false
        return job.reason == JobReason.RETRY || !deadline.isOver(requestedAt, job.createdAt)
    }

    /**
     * 카테고리가 있는 정리 실패 저장물을 이 작업이 마무리해도 되는가. 가장 최근 정리 작업이 다시 정리이면 그 요청부터 동의를 줄곧 유지했어야
     * 한다. 다시 정리의 벡터 작업 대신 메모 벡터 작업이 마무리할 때도 철회 뒤 다시 동의한 다시 정리를 이어 가지 않는다(PRD COMMON-03).
     */
    private fun keptRetryConsent(item: SavedItem): Boolean {
        if (!item.keepsCollectionOnRetry()) return true
        val latest = jobRepository.findLatestAnalyze(item.id!!)?.takeIf { it.reason == JobReason.RETRY } ?: return true
        return consentService.keptAiTransferConsent(item.memberId, latest.createdAt, null)
    }

    /**
     * 요약도 메모도 없는 저장물에 남은 벡터(지운 메모로 만든 것)를 지운다. 외부 호출 없이 저장소만 읽고 지운다.
     * 읽은 버전 이하로 만든 벡터만 지워, 그 뒤 다시 쓴 메모로 만든 벡터는 남긴다.
     */
    private fun deleteEmbeddingIfNoContent(savedItemId: Long) {
        val current = itemRepository.findById(savedItemId)?.takeIf { it.deletedAt == null } ?: return
        if (!hasContent(current)) itemRepository.deleteEmbeddingUpTo(savedItemId, current.version)
    }

    private fun embed(job: ProcessingJob, item: SavedItem, text: String): SavedItemEmbedding {
        val response = llmErrorAsJobFailure {
            llmService.embed(
                memberId = item.memberId,
                request = EmbeddingRequest(EmbeddingTask.DOCUMENT, text, title = item.title),
                processingJobId = job.id,
            )
        }
        return SavedItemEmbedding(
            savedItemId = item.id!!,
            memberId = item.memberId,
            vector = response.vector,
            embeddingModel = response.model,
            savedItemVersion = item.version,
            createdAt = clock.instant(),
        )
    }

    companion object {
        private val log = LoggerFactory.getLogger(EmbedJobHandler::class.java)

        /** 벡터를 만들 재료(요약이나 메모)가 있는지. */
        fun hasContent(item: SavedItem): Boolean = !item.summary.isNullOrBlank() || !item.memo.isNullOrBlank()

        /** 벡터로 만들 본문. 제목은 따로 넘긴다. 요약도 메모도 없으면 null 이다(실험에서 내용 없는 저장물이 검색을 흐렸다). */
        fun documentText(item: SavedItem, keywords: List<String>): String? {
            val summary = item.summary?.takeIf { it.isNotBlank() }
            val memo = item.memo?.takeIf { it.isNotBlank() }
            if (!hasContent(item)) return null
            return listOfNotNull(
                summary,
                keywords.takeIf { it.isNotEmpty() }?.joinToString(", ")?.let { "주제어: $it" },
                memo?.let { "메모: $it" },
            ).joinToString("\n")
        }
    }
}
