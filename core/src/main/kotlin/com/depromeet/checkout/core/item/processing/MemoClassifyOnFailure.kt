package com.depromeet.checkout.core.item.processing

import com.depromeet.checkout.core.item.ItemFailReason
import com.depromeet.checkout.core.item.ProcessStatus
import com.depromeet.checkout.core.item.SavedItem
import com.depromeet.checkout.core.item.SavedItemRepository
import com.depromeet.checkout.core.item.scheduleAutoRetry
import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.job.ProcessingJobRepository
import org.slf4j.Logger
import java.time.Instant

/**
 * 처음 정리 · 다시 정리를 끝내 실패시킨 [job](정리 · 벡터)의 저장물을 [reason] 의 정리 실패로 끝낸다([SavedItemRepository.failProcessing]).
 * 메모로 분류할 저장물이면([SavedItem.classifiesMemoOnFailure]) 메모 자동 분류 작업과 메모 벡터 작업을 만들고 ID 를 돌려준다(PRD PROCESS-02,
 * spec `be/api-import.md` 2절).
 *
 * 작업을 먼저 만들고 정리 실패로 바꾼다. 상세가 처음 정리 실패로 보일 때 이미 분류 중이게 하려는 것이다. 작업을 만들다 실패해도 정리 실패로는
 * 바꾼다. 돌려준 작업은 서비스가 바로 발행한다. 재발행(10분)에 맡기면 분류 5분 제한에 걸린다.
 *
 * 한 번에 담은 것의 첫 일시적 오류면 정리 실패로 끝내지 않고 정리 전으로 두어 30분 뒤에 한 번 더 정리한다([scheduleAutoRetry]).
 */
internal fun failAndClassifyMemo(
    job: ProcessingJob,
    reason: ItemFailReason,
    itemRepository: SavedItemRepository,
    jobRepository: ProcessingJobRepository,
    now: Instant,
    log: Logger,
): List<Long> {
    if (reason == ItemFailReason.TEMPORARY && autoRetry(job, itemRepository, jobRepository, now, log)) {
        return emptyList()
    }
    return try {
        startMemoClassify(job, itemRepository, jobRepository, now, log)
    } finally {
        itemRepository.failProcessing(job.savedItemId, reason, now)
    }
}

/** 한 번 더 정리하기로 했으면 참이다. 작업을 만들지 못하면 남기고 거짓이라 정리 실패로 끝난다. */
private fun autoRetry(
    job: ProcessingJob,
    itemRepository: SavedItemRepository,
    jobRepository: ProcessingJobRepository,
    now: Instant,
    log: Logger,
): Boolean {
    val item = itemRepository.findById(job.savedItemId) ?: return false
    val scheduled = try {
        jobRepository.scheduleAutoRetry(item, now)
    } catch (e: Exception) {
        log.warn(
            "자동으로 한 번 더 정리하는 작업을 만들지 못했다: jobId={}, savedItemId={}, cause={}",
            job.id,
            job.savedItemId,
            e.javaClass.simpleName,
        )
        false
    }
    if (scheduled) itemRepository.updateProcessStatus(job.savedItemId, ProcessStatus.PENDING, null, now)
    return scheduled
}

/**
 * 메모 자동 분류 작업과 메모 벡터 작업을 만든다. 메모 벡터 작업은 메모를 고칠 때와 같다(`ItemWriteService.changeMemo`).
 * 두 작업은 따로 만들어 하나를 만들다 실패해도 다른 하나는 돌려준다.
 */
private fun startMemoClassify(
    job: ProcessingJob,
    itemRepository: SavedItemRepository,
    jobRepository: ProcessingJobRepository,
    now: Instant,
    log: Logger,
): List<Long> {
    val item = itemRepository.findById(job.savedItemId)
    if (item == null || item.deletedAt != null || !item.classifiesMemoOnFailure()) return emptyList()
    return listOfNotNull(
        createNextJob(
            job,
            ProcessingJob.create(item.id!!, JobType.ANALYZE, JobReason.MEMO_CLASSIFY, now),
            jobRepository,
            log,
        ),
        createNextJob(
            job,
            ProcessingJob.create(item.id, JobType.EMBED, JobReason.MEMO_CHANGED, now),
            jobRepository,
            log,
        ),
    )
}

/** 실패 직후 이어지는 작업을 만든다. 만들지 못하면 남기고 null 이다. 다른 작업은 그대로 만들고 발행한다. */
private fun createNextJob(
    job: ProcessingJob,
    next: ProcessingJob,
    jobRepository: ProcessingJobRepository,
    log: Logger,
): Long? = try {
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
