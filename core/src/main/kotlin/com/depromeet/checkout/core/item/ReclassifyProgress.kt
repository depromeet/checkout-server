package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.job.JobStatus
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.member.Member
import java.time.Duration
import java.time.Instant

/** 재분류는 요청하고 [LIMIT] 안에 끝난다. 지나면 그 재분류는 끝난 것이고 분류 중 오류다(spec `be/api-collection.md` S-9, PRD PROCESS-02). */
object ReclassifyTimeLimit {
    val LIMIT: Duration = Duration.ofMinutes(5)

    /** [requestedAt] 에 만든 재분류가 [now] 에 시간을 넘겼는가. */
    fun isOver(requestedAt: Instant, now: Instant): Boolean = !now.isBefore(requestedAt.plus(LIMIT))

    /**
     * 재분류가 철회로 결과 없이 끝나는가. 요청부터 끝날 때까지(5분이 지났으면 5분까지, 아니면 지금까지) 외부 AI 전송 동의를 줄곧 유지하지
     * 않았으면 그렇다([Member.keptAiTransferConsent]). 5분이 지난 뒤의 철회는 이미 끝난 재분류를 바꾸지 않는다. [member] 가 없으면 그렇다.
     */
    fun endsByWithdrawal(member: Member?, requestedAt: Instant, now: Instant): Boolean =
        member?.keptAiTransferConsent(requestedAt, consentUntil(requestedAt, now)) != true

    /** 동의를 봐야 하는 끝. 5분이 지났으면 5분이 되는 시각, 아니면 null(지금까지)이다. */
    fun consentUntil(requestedAt: Instant, now: Instant): Instant? =
        if (isOver(requestedAt, now)) requestedAt.plus(LIMIT) else null

    /**
     * 끝난 재분류가 철회 뒤에 끝났는가. 요청부터 [endedAt](5분을 넘었으면 5분)까지 철회 기록이 있으면 그렇다. 실행 중에 철회하고 다른 오류로
     * 실패한 작업도 결과 없이 끝난 것으로 본다. 끝난 뒤의 철회는 보지 않는다. [member] 가 없으면 그렇다.
     */
    fun withdrewBefore(member: Member?, requestedAt: Instant, endedAt: Instant): Boolean =
        member?.keptAiTransferConsent(requestedAt, minOf(endedAt, requestedAt.plus(LIMIT))) != true
}

/**
 * 저장물의 재분류 진행 상태. 정리가 끝난 미분류 저장물([SavedItem.canReclassify])만 가장 최근 재분류 작업으로 정하고, 그 밖은 재분류 중도
 * 결과도 아니다.
 *
 * - 진행 중인 작업: 요청부터 끝날 때까지 철회했으면([ReclassifyTimeLimit.endsByWithdrawal]) 결과 없이 끝날 작업이라 재분류 중도
 *   결과도 아니다. 철회를 먼저 본다. 그다음 요청하고 5분이 지났으면 분류 중 오류다. 5분이 지난 뒤의 철회는 오류를 바꾸지 않는다
 * - 실패한 작업: 동의 철회로 끝났거나 끝나기 전에 철회했으면([ReclassifyTimeLimit.withdrewBefore]) 결과가 없고, 그 밖은 분류 중 오류다
 * - 끝난 작업: 아직 미분류라 못 찾음이다
 *
 * [member] 는 저장물 주인이다. 없으면 보낼 수 없는 회원으로 본다.
 */
data class ReclassifyProgress(val inProgress: Boolean, val result: LastReclassifyResult?) {
    companion object {
        private val NONE = ReclassifyProgress(inProgress = false, result = null)

        fun of(item: SavedItem, latestJob: ProcessingJob?, member: Member?, now: Instant): ReclassifyProgress {
            if (!item.canReclassify() || latestJob == null) return NONE
            return when (latestJob.status) {
                JobStatus.PENDING, JobStatus.QUEUED, JobStatus.RUNNING -> when {
                    ReclassifyTimeLimit.endsByWithdrawal(member, latestJob.createdAt, now) -> NONE
                    ReclassifyTimeLimit.isOver(
                        latestJob.createdAt,
                        now,
                    ) -> NONE.copy(result = LastReclassifyResult.ERROR)
                    else -> ReclassifyProgress(inProgress = true, result = null)
                }
                JobStatus.FAILED ->
                    if (latestJob.lastErrorCode == AnalyzeJobHandler.ERROR_RECLASSIFY_WITHDRAWN ||
                        ReclassifyTimeLimit.withdrewBefore(
                            member,
                            latestJob.createdAt,
                            latestJob.completedAt ?: latestJob.statusChangedAt,
                        )
                    ) {
                        NONE
                    } else {
                        NONE.copy(result = LastReclassifyResult.ERROR)
                    }
                JobStatus.DONE -> NONE.copy(result = LastReclassifyResult.NOT_FOUND)
            }
        }
    }
}
