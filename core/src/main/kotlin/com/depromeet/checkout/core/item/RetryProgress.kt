package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.member.Member

/**
 * 카테고리가 있는 정리 실패 저장물([SavedItem.keepsCollectionOnRetry])의 다시 정리(I-3) 진행 상태. 상세(S-3) `retry` 의 `IN_PROGRESS`,
 * 정리 상태 카드의 `retryable`, 다시 정리(I-3)의 409 가 같은 기준을 쓴다(spec `be/api-collection.md` S-3 `retry`).
 *
 * 진행 중인 다시 정리 작업(정리 · 이어지는 벡터, [com.depromeet.checkout.core.job.ProcessingJobRepository.findActiveRetry])이 있고,
 * 그 작업을 만든 뒤 외부 AI 전송 동의를 줄곧 유지했으면 다시 정리하는 중이다. 철회했으면 다시 동의했어도 결과 없이 끝날 작업이라
 * 다시 정리하는 중이 아니다(PRD COMMON-03). 워커도 같은 기준으로 결과 없이 끝낸다([AnalyzeJobHandler], [EmbedJobHandler]).
 * 정리와 벡터 사이의 철회는 정리 작업이 결과를 저장할 때 본다.
 */
object RetryProgress {
    /** [activeRetry] 는 [item] 의 진행 중인 다시 정리 작업, [member] 는 저장물 주인이다. 주인이 없으면 보낼 수 없는 회원으로 본다. */
    fun inProgress(item: SavedItem, activeRetry: List<ProcessingJob>, member: Member?): Boolean {
        if (!item.keepsCollectionOnRetry()) return false
        val jobs = activeRetry.filter { it.savedItemId == item.id && it.reason == JobReason.RETRY }
        if (jobs.isEmpty()) return false
        return !endsByWithdrawal(jobs, member)
    }

    /** 진행 중인 다시 정리 작업 [jobs] 가 철회로 결과 없이 끝나는가. 가장 먼저 만든 작업부터 지금까지 동의를 유지하지 않았으면 그렇다. */
    fun endsByWithdrawal(jobs: List<ProcessingJob>, member: Member?): Boolean =
        member?.keptAiTransferConsent(jobs.minOf { it.createdAt }, null) != true
}
