package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobStatus
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.member.Member
import java.time.Duration
import java.time.Instant

/** 재분류는 요청하고 [LIMIT] 안에 끝난다. 지나면 그 재분류는 끝난 것이고 분류 중 오류다(spec `be/api-collection.md` S-9, PRD PROCESS-02). */
object ReclassifyTimeLimit {
    val LIMIT: Duration = Duration.ofMinutes(5)

    /** 5분 제한과 철회 규칙을 따르는 자동 분류 작업의 사유. 재분류(S-9)와 메모 자동 분류(S-6)다. */
    val CLASSIFY_REASONS: Set<JobReason> = setOf(JobReason.CATEGORY_CHANGED, JobReason.MEMO_CLASSIFY)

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

    /**
     * 마지막 분류가 끝난 시각([SavedItem.memoWrittenAfter] 의 기준). [latestAnalyze] 는 저장물의 가장 최근 정리 작업이다.
     * 끝난 작업은 끝난 시각, 진행 중인 작업은 요청하고 [LIMIT] 가 되는 시각(그때 오류로 끝난다)이다. 자동 분류 작업은 늦게 끝났어도
     * 요청하고 [LIMIT] 가 되는 시각을 넘기지 않는다. 정리 작업이 없으면 null 이다.
     *
     * 동의 철회로 결과 없이 끝난 재분류는 분류로 세지 않고 null 이다. 그 재분류를 받아들일 때 이미 앞 분류 뒤에 쓴 메모가 있었으므로,
     * 앞 분류 시각을 다시 읽지 않아도 메모가 남아 있으면 고친 것으로 볼 수 있다.
     */
    fun lastClassifiedAt(latestAnalyze: ProcessingJob?, member: Member?, now: Instant): Instant? {
        val job = latestAnalyze ?: return null
        if (job.reason in CLASSIFY_REASONS && endedByWithdrawal(job, member, now)) return null
        val endedAt = when (job.status) {
            JobStatus.DONE, JobStatus.FAILED -> job.completedAt ?: job.statusChangedAt
            JobStatus.PENDING, JobStatus.QUEUED, JobStatus.RUNNING -> job.createdAt.plus(LIMIT)
        }
        // 자동 분류는 요청하고 5분이 되면 끝난 것이다. 워커가 그 뒤에 실패로 끝내도 그때를 넘기지 않는다(spec S-9).
        return if (job.reason in CLASSIFY_REASONS) minOf(endedAt, job.createdAt.plus(LIMIT)) else endedAt
    }

    /** 자동 분류 작업이 동의 철회로 결과 없이 끝났거나 끝날 것인가. [ReclassifyProgress] 와 같은 기준이다. */
    fun endedByWithdrawal(job: ProcessingJob, member: Member?, now: Instant): Boolean = when (job.status) {
        JobStatus.PENDING, JobStatus.QUEUED, JobStatus.RUNNING -> endsByWithdrawal(member, job.createdAt, now)
        JobStatus.FAILED ->
            job.lastErrorCode == AnalyzeJobHandler.ERROR_RECLASSIFY_WITHDRAWN ||
                withdrewBefore(member, job.createdAt, job.completedAt ?: job.statusChangedAt)
        JobStatus.DONE -> false
    }
}

/**
 * 저장물의 자동 분류(재분류 · 메모 자동 분류) 진행 상태. 자동 분류 대상([SavedItem.isAutoClassifyTarget], 정리가 끝났거나 실패한
 * 미분류 · AI 기타)만 가장 최근 정리 작업으로 정한다. 그 작업이 자동 분류 작업이 아니거나 대상이 아니면 분류 중도 결과도 아니다.
 *
 * - 진행 중인 작업: 요청부터 끝날 때까지 철회했으면([ReclassifyTimeLimit.endsByWithdrawal]) 결과 없이 끝날 작업이라 재분류 중도
 *   결과도 아니다. 철회를 먼저 본다. 그다음 요청하고 5분이 지났으면 분류 중 오류다. 5분이 지난 뒤의 철회는 오류를 바꾸지 않는다
 * - 실패한 작업: 동의 철회로 끝났거나 끝나기 전에 철회했으면([ReclassifyTimeLimit.withdrewBefore]) 결과가 없고, 그 밖은 분류 중 오류다
 *   (카테고리는 기타가 된다, [AnalyzeJobHandler])
 * - 끝난 작업: 아직 미분류면 못 찾음이고, AI 가 기타를 찾았으면 결과가 없다
 * - 메모를 지운 메모 자동 분류: 상태보다 먼저 본다. 미분류면 못 찾음이고, 카테고리가 있으면 그대로 두어 결과가 없다(spec S-9)
 *
 * [member] 는 저장물 주인이다. 없으면 보낼 수 없는 회원으로 본다.
 */
data class ReclassifyProgress(val inProgress: Boolean, val result: LastReclassifyResult?) {
    companion object {
        private val NONE = ReclassifyProgress(inProgress = false, result = null)

        fun of(item: SavedItem, latestJob: ProcessingJob?, member: Member?, now: Instant): ReclassifyProgress {
            if (!item.isAutoClassifyTarget() ||
                latestJob == null ||
                latestJob.reason !in ReclassifyTimeLimit.CLASSIFY_REASONS
            ) {
                return NONE
            }
            // 메모를 지워 메모 자동 분류할 재료가 없다. 워커가 결과 없이 끝내고([AnalyzeJobHandler]) 기타로 두지 않는다.
            val memoGone = latestJob.reason == JobReason.MEMO_CLASSIFY && !item.startsMemoClassify(item.memo)
            return when (latestJob.status) {
                JobStatus.PENDING, JobStatus.QUEUED, JobStatus.RUNNING -> when {
                    // 워커는 메모를 시간 초과 · 철회보다 먼저 본다.
                    memoGone -> noMaterial(item)
                    ReclassifyTimeLimit.endsByWithdrawal(member, latestJob.createdAt, now) -> NONE
                    ReclassifyTimeLimit.isOver(
                        latestJob.createdAt,
                        now,
                    ) -> NONE.copy(result = LastReclassifyResult.ERROR)
                    else -> ReclassifyProgress(inProgress = true, result = null)
                }
                JobStatus.FAILED ->
                    // 새 메모 · 다시 정리로 대신해 끝낸 작업은 결과 없이 끝난 것이다.
                    if (latestJob.lastErrorCode == AnalyzeJobHandler.ERROR_MEMO_CLASSIFY_SUPERSEDED) {
                        NONE
                    } else if (latestJob.lastErrorCode == AnalyzeJobHandler.ERROR_RECLASSIFY_WITHDRAWN ||
                        ReclassifyTimeLimit.withdrewBefore(
                            member,
                            latestJob.createdAt,
                            latestJob.completedAt ?: latestJob.statusChangedAt,
                        )
                    ) {
                        NONE
                    } else if (memoGone && !item.isAiEtc()) {
                        // 메모를 지운 뒤 실패해 기타로 두지 않았다. AI 기타면 실패 처리가 기타로 둔 것일 수 있어 오류로 본다.
                        noMaterial(item)
                    } else {
                        NONE.copy(result = LastReclassifyResult.ERROR)
                    }
                // AI 가 기타를 찾았으면 결과가 없다. 오류로 끝난 기타는 실패한 작업이라 여기 오지 않는다.
                JobStatus.DONE ->
                    if (item.category == null) NONE.copy(result = LastReclassifyResult.NOT_FOUND) else NONE
            }
        }

        /** 재료가 없어 결과 없이 끝난 자동 분류. 미분류면 못 찾음이고, 카테고리가 있으면 그대로 두어 결과가 없다. */
        private fun noMaterial(item: SavedItem): ReclassifyProgress =
            if (item.category == null) NONE.copy(result = LastReclassifyResult.NOT_FOUND) else NONE

        private fun SavedItem.isAiEtc() = category == Category.ETC && categorySource == CategorySource.AI
    }
}
