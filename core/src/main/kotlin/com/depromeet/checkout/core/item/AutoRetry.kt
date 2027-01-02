package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.job.ProcessingJobRepository
import java.time.Duration
import java.time.Instant

/** 한 번에 담은 것이 일시적 오류로 실패하면 이만큼 뒤에 한 번 더 정리한다(PRD IMPORT-03). */
private val AUTO_RETRY_AFTER: Duration = Duration.ofMinutes(30)

/**
 * 처음 정리가 일시적 오류로 끝난 [item] 을 자동으로 한 번 더 정리하기로 하면 작업을 만들고 참을 돌려준다. 참이면 부르는 쪽이 정리 실패 대신
 * 정리 전으로 둔다. 작업 실패(`failAndClassifyMemo`)와 정리 마감([ItemWriteService.failOverdueProcessing])이 함께 쓴다.
 *
 * 한 번에 담은 저장물이고 이번이 처음일 때만 한다. 하나씩 담은 것과, 정리 실패로 남아 있다가 사용자가 다시 정리한 것은 하지 않는다.
 * 요청 시각을 정리할 때(30분 뒤)로 정해, 1시간 안에 시작해야 하는 것도 그때부터 센다. 발행은 차례가 되면 예약 작업이 한다.
 *
 * 실패 처리와 정리 마감이 겹치면 먼저 온 쪽이 만든다. 뒤에 온 쪽도 참을 받아, 한 번 더 정리하기로 한 것을 정리 실패로 바꾸지 않는다.
 */
internal fun ProcessingJobRepository.scheduleAutoRetry(item: SavedItem, now: Instant): Boolean {
    if (item.importBatchId == null || !item.isAlive() || item.processStatus !in SavedItem.BEING_PROCESSED) return false
    val itemId = item.id!!
    if (findLatestAnalyze(itemId)?.let { it.reason == JobReason.AUTO_RETRY && it.status.isActive } == true) return true
    if (findAutoRetried(listOf(itemId)).isNotEmpty()) return false
    create(ProcessingJob.create(itemId, JobType.ANALYZE, JobReason.AUTO_RETRY, now.plus(AUTO_RETRY_AFTER)))
    return true
}
