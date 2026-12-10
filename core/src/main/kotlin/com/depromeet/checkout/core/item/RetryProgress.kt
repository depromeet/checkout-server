package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobStatus
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.member.Member
import java.time.Instant

/**
 * 카테고리가 있는 정리 실패 저장물([SavedItem.keepsCollectionOnRetry])의 다시 정리(I-3) 진행 상태. 상세(S-3) `retry` 의 `IN_PROGRESS`,
 * 정리 상태 카드의 `retryable`, 다시 정리(I-3)의 409, 다시 정리 중 메모 자동 분류를 만들지 않는 것이 같은 기준을 쓴다
 * (PRD 4-1 '정리 실패 · 카테고리 있음' 버튼 로딩, spec `be/api-collection.md` S-3 `retry`).
 *
 * 다시 정리(RETRY)의 정리 · 벡터 작업이 진행 중이거나, 가장 최근 정리 작업이 끝난(DONE) 다시 정리이고 벡터 작업이 진행 중이면 다시
 * 정리가 이어지는 중이다. 벡터 작업은 사유를 가리지 않는다. 다시 정리의 벡터 작업이 대기 중인 메모 벡터 작업에 막혀 만들어지지 않으면 그 메모 벡터
 * 작업이 다시 정리를 마무리하기 때문이다([embedFinishesProcessing]).
 *
 * 요청하고 5분 마감([ProcessingDeadline])이 지났으면 정리 실패(일시적 오류)로 끝난 것이라 다시 정리하는 중이 아니다.
 *
 * 다시 정리를 요청한 뒤 외부 AI 전송 동의를 철회한 적이 있으면 다시 동의했어도 결과 없이 끝날 다시 정리라 다시 정리하는 중이 아니다
 * (PRD COMMON-03). 워커도 같은 기준으로 결과 없이 끝내거나 마무리하지 않는다([AnalyzeJobHandler], [EmbedJobHandler]).
 */
object RetryProgress {
    /**
     * 이어지는 다시 정리를 처음 요청한 시각. 없으면 null 이다. [activeRetry] 는 진행 중인 다시 정리 작업, [latestAnalyze] 는 저장물의
     * 가장 최근 정리 작업, [embedActive] 는 진행 중인 벡터 작업이 있는지다. 동의는 보지 않는다.
     */
    fun requestedAt(
        item: SavedItem,
        activeRetry: List<ProcessingJob>,
        latestAnalyze: ProcessingJob?,
        embedActive: Boolean,
    ): Instant? {
        if (!item.keepsCollectionOnRetry()) return null
        val active = activeRetry.filter { it.savedItemId == item.id && it.reason == JobReason.RETRY }
        val handedOver = latestAnalyze?.takeIf {
            it.reason == JobReason.RETRY && it.status == JobStatus.DONE && embedActive
        }
        return (active + listOfNotNull(handedOver)).minOfOrNull { it.createdAt }
    }

    /**
     * 다시 정리하는 중인가. 이어지는 다시 정리가 있고 그 요청부터 지금까지 동의를 유지했어야 하고, 요청하고 5분 마감([ProcessingDeadline])이
     * 지나지 않았어야 한다. 마감이 지난 다시 정리는 정리 실패(일시적 오류)로 끝난 것이다. [member] 가 없으면 아니다.
     */
    fun inProgress(
        item: SavedItem,
        activeRetry: List<ProcessingJob>,
        latestAnalyze: ProcessingJob?,
        embedActive: Boolean,
        member: Member?,
        deadline: ProcessingDeadline,
        now: Instant,
    ): Boolean {
        val requestedAt = requestedAt(item, activeRetry, latestAnalyze, embedActive) ?: return false
        return keptConsent(requestedAt, member) && !deadline.isOver(requestedAt, member, now)
    }

    /** [requestedAt] 부터 지금까지 외부 AI 전송 동의를 줄곧 유지했는가. */
    fun keptConsent(requestedAt: Instant, member: Member?): Boolean =
        member?.keptAiTransferConsent(requestedAt, null) == true
}
