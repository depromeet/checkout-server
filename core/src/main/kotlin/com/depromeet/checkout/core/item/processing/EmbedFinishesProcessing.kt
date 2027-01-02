package com.depromeet.checkout.core.item.processing

import com.depromeet.checkout.core.item.ProcessStatus
import com.depromeet.checkout.core.item.SavedItem
import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobStatus
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.job.ProcessingJobRepository

/**
 * 벡터 작업 [job] 이 정리 중인 저장물 [item] 의 정리를 마무리하는가. 마무리하는 작업은 끝날 때 저장물을 정리 완료 · 정리 실패로 바꾸고,
 * 외부 AI 로 보낼 수 없어 건너뛰면 정리 전으로 둔다([EmbedJobHandler], [pauseForAiTransferWithdrawal]). 두 경로가 이 함수 하나를 쓴다.
 *
 * 처음 정리 · 다시 정리(INITIAL · RETRY · AUTO_RETRY)의 벡터 작업은 마무리한다. 메모 변경 · 재분류의 벡터 작업은 같은 저장물에 진행 중인 정리 작업이
 * 없을 때만 마무리한다. 진행 중인 정리 작업이 있으면 그 작업이 마무리하고, 없으면 정리의 벡터 작업이 대기 중인 이 작업에 막혀
 * 생기지 않은 것이라 이 작업이 마무리하지 않으면 정리 중에서 멈춘다.
 *
 * 카테고리가 있는 정리 실패 저장물([SavedItem.keepsCollectionOnRetry])은 정리 중이 아니어도 다시 정리(I-3)의 벡터 작업이 마무리한다.
 * 다시 정리의 벡터 작업이 대기 중인 메모 벡터 작업에 막혀 생기지 않았을 수 있어, 가장 최근 정리 작업이 끝난(DONE) 다시 정리이면 다른
 * 벡터 작업도 마무리한다. 그래서 다시 정리의 벡터가 실패한 뒤 메모를 고쳐 벡터가 만들어지면 정리 완료가 된다. 다만 실패 직후나 메모를 고칠 때
 * 메모 자동 분류가 시작됐으면 가장 최근 정리 작업이 그 분류라 마무리하지 않고 정리 실패로 남는다.
 * 다시 정리를 요청한 뒤 동의를 줄곧 유지했는지는 [EmbedJobHandler] 가 따로 본다(PRD COMMON-03, `RetryProgress` 와 같은 기준).
 */
internal fun embedFinishesProcessing(
    job: ProcessingJob,
    item: SavedItem,
    jobRepository: ProcessingJobRepository,
): Boolean {
    require(job.jobType == JobType.EMBED) { "벡터 작업이 아니다: ${job.jobType}" }
    if (item.keepsCollectionOnRetry()) {
        if (job.reason == JobReason.RETRY) return true
        val latest = jobRepository.findLatestAnalyze(item.id!!) ?: return false
        return latest.reason == JobReason.RETRY && latest.status == JobStatus.DONE
    }
    if (item.processStatus != ProcessStatus.PROCESSING) return false
    if (job.reason.isProcessing) return true
    return !jobRepository.existsActiveAnalyze(item.id!!)
}
