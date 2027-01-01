package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.job.JobStatus
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.member.Member
import java.time.Duration
import java.time.Instant

/**
 * 자동 분류(재분류 · 메모 자동 분류)가 끝나야 하는 시각([endsAt]). 지나면 그 분류는 끝난 것이고 자동 분류 오류다(PRD PROCESS-02).
 *
 * - 재분류: 요청하고 [LIMIT] (spec `be/api-collection.md` S-9)
 * - 메모 자동 분류: 시작하고 [LIMIT]. 작업이 밀려 기다린 시간은 넣지 않고, 요청하고 [START_LIMIT] 안에 시작하지 못해도 오류다(spec 같은 문서 S-6)
 */
object ReclassifyTimeLimit {
    val LIMIT: Duration = Duration.ofMinutes(5)
    val START_LIMIT: Duration = Duration.ofHours(1)

    /** [job] 이 끝나야 하는 시각. 아직 시작하지 않은 메모 자동 분류면 시작해야 하는 시각이다. */
    fun endsAt(job: ProcessingJob): Instant = when {
        !job.reason.isMemoClassify -> job.createdAt.plus(LIMIT)
        else -> job.countedFrom?.plus(LIMIT) ?: job.createdAt.plus(START_LIMIT)
    }

    /** [job] 이 [now] 에 시간을 넘겼는가. */
    fun isOver(job: ProcessingJob, now: Instant): Boolean = !now.isBefore(endsAt(job))

    /**
     * 자동 분류가 철회로 결과 없이 끝나는가. 요청부터 끝날 때까지(시간을 넘겼으면 [endsAt] 까지, 아니면 지금까지) 외부 AI 전송 동의를 줄곧
     * 유지하지 않았으면 그렇다([Member.keptAiTransferConsent]). 시간을 넘긴 뒤의 철회는 이미 끝난 분류를 바꾸지 않는다. [member] 가 없으면 그렇다.
     */
    fun endsByWithdrawal(member: Member?, job: ProcessingJob, now: Instant): Boolean =
        member?.keptAiTransferConsent(job.createdAt, consentUntil(job, now)) != true

    /** 동의를 봐야 하는 끝. 시간을 넘겼으면 [endsAt], 아니면 null(지금까지)이다. */
    fun consentUntil(job: ProcessingJob, now: Instant): Instant? = if (isOver(job, now)) endsAt(job) else null

    /**
     * 끝난 자동 분류가 철회 뒤에 끝났는가. 요청부터 [endedAt](시간을 넘겼으면 [endsAt])까지 철회 기록이 있으면 그렇다. 실행 중에 철회하고 다른 오류로
     * 실패한 작업도 결과 없이 끝난 것으로 본다. 끝난 뒤의 철회는 보지 않는다. [member] 가 없으면 그렇다.
     */
    fun withdrewBefore(member: Member?, job: ProcessingJob, endedAt: Instant): Boolean =
        member?.keptAiTransferConsent(job.createdAt, minOf(endedAt, endsAt(job))) != true

    /**
     * 마지막 분류가 끝난 시각([SavedItem.memoWrittenAfter] 의 기준). [latestAnalyze] 는 저장물의 가장 최근 정리 작업이다.
     * 끝난 작업은 끝난 시각, 진행 중인 작업은 [endsAt](그때 오류로 끝난다)이다. 자동 분류 작업은 늦게 끝났어도 [endsAt] 을 넘기지 않는다.
     * 정리 작업이 없으면 null 이다.
     *
     * 동의 철회로 결과 없이 끝난 재분류는 분류로 세지 않고 null 이다. 그 재분류를 받아들일 때 이미 앞 분류 뒤에 쓴 메모가 있었으므로,
     * 앞 분류 시각을 다시 읽지 않아도 메모가 남아 있으면 고친 것으로 볼 수 있다. 메모를 써서 시작한 분류가 대상이 아니게 되어 결과 없이
     * 끝난 것([ItemJobError.MEMO_CLASSIFY_NO_RESULT])도 같다.
     */
    fun lastClassifiedAt(latestAnalyze: ProcessingJob?, member: Member?, now: Instant): Instant? {
        val job = latestAnalyze ?: return null
        if (job.reason.isAutoClassify && endedByWithdrawal(job, member, now)) return null
        if (job.lastErrorCode == ItemJobError.MEMO_CLASSIFY_NO_RESULT.name) return null
        val endedAt = if (job.status.isActive) endsAt(job) else job.completedAt ?: job.statusChangedAt
        // 자동 분류는 시간을 넘기면 끝난 것이다. 워커가 그 뒤에 실패로 끝내도 그때를 넘기지 않는다(spec S-9).
        return if (job.reason.isAutoClassify) minOf(endedAt, endsAt(job)) else endedAt
    }

    /** 자동 분류 작업이 동의 철회로 결과 없이 끝났거나 끝날 것인가. [ReclassifyProgress] 와 같은 기준이다. */
    fun endedByWithdrawal(job: ProcessingJob, member: Member?, now: Instant): Boolean = when {
        job.status.isActive -> endsByWithdrawal(member, job, now)
        job.status == JobStatus.FAILED ->
            job.lastErrorCode == ItemJobError.RECLASSIFY_WITHDRAWN.name ||
                withdrewBefore(member, job, job.completedAt ?: job.statusChangedAt)
        else -> false
    }
}

/**
 * 저장물의 자동 분류(재분류 · 메모 자동 분류) 진행 상태. 자동 분류 대상([SavedItem.isAutoClassifyTarget], 정리가 끝났거나 실패한
 * AI 기타)만 가장 최근 정리 작업으로 정한다. 그 작업이 자동 분류 작업이 아니거나 대상이 아니면 분류 중도 결과도 아니다.
 *
 * - 진행 중인 작업: 요청부터 끝날 때까지 철회했으면([ReclassifyTimeLimit.endsByWithdrawal]) 결과 없이 끝날 작업이라 재분류 중도
 *   결과도 아니다. 철회를 먼저 본다. 그다음 시간을 넘겼으면([ReclassifyTimeLimit.endsAt]) 분류 중 오류다. 그 뒤의 철회는 오류를 바꾸지 않는다
 * - 실패한 작업: 동의 철회로 끝났거나 끝나기 전에 철회했으면([ReclassifyTimeLimit.withdrewBefore]) 결과가 없고, 그 밖은 분류 중 오류다
 *   (카테고리는 기타가 된다, `AnalyzeJobHandler`)
 * - 끝난 작업: 결과가 없다. 기타를 찾은 것도 같다
 * - 메모를 지운 메모 자동 분류: 상태보다 먼저 본다. 카테고리를 그대로 두어 결과가 없다(spec S-9)
 * - 위 둘에서 카테고리가 없으면 못 찾음이다. 카테고리를 정하지 못하면 기타로 두므로 옛 앱이 카테고리 없이 남긴 저장물에만 나온다
 *
 * [member] 는 저장물 주인이다. 없으면 보낼 수 없는 회원으로 본다.
 */
data class ReclassifyProgress(val inProgress: Boolean, val result: LastReclassifyResult?) {
    companion object {
        private val NONE = ReclassifyProgress(inProgress = false, result = null)

        fun of(item: SavedItem, latestJob: ProcessingJob?, member: Member?, now: Instant): ReclassifyProgress {
            if (!item.isAutoClassifyTarget() ||
                latestJob == null ||
                !latestJob.reason.isAutoClassify
            ) {
                return NONE
            }
            // 메모를 지워 메모 자동 분류할 재료가 없다. 워커가 결과 없이 끝내고(`AnalyzeJobHandler`) 기타로 두지 않는다.
            val memoGone = latestJob.reason.isMemoClassify && !item.startsMemoClassify(item.memo)
            return when {
                latestJob.status.isActive -> when {
                    // 워커는 메모를 시간 초과 · 철회보다 먼저 본다.
                    memoGone -> noMaterial(item)
                    ReclassifyTimeLimit.endsByWithdrawal(member, latestJob, now) -> NONE
                    ReclassifyTimeLimit.isOver(latestJob, now) -> NONE.copy(result = LastReclassifyResult.ERROR)
                    else -> ReclassifyProgress(inProgress = true, result = null)
                }
                latestJob.status == JobStatus.FAILED ->
                    // 새 메모 · 다시 정리로 대신해 끝낸 작업은 결과 없이 끝난 것이다.
                    if (latestJob.lastErrorCode == ItemJobError.MEMO_CLASSIFY_SUPERSEDED.name) {
                        NONE
                    } else if (latestJob.lastErrorCode == ItemJobError.MEMO_CLASSIFY_NO_RESULT.name) {
                        // 메모를 지우는 등 대상이 아니게 되어 끝낸 작업이다. 끝나기 전과 같은 결과를 준다.
                        noMaterial(item)
                    } else if (latestJob.lastErrorCode == ItemJobError.RECLASSIFY_WITHDRAWN.name ||
                        ReclassifyTimeLimit.withdrewBefore(
                            member,
                            latestJob,
                            latestJob.completedAt ?: latestJob.statusChangedAt,
                        )
                    ) {
                        NONE
                    } else if (memoGone) {
                        // 메모를 지운 뒤 실패해 기타로 두지 않았다. 이미 있던 카테고리(AI 가 고른 기타 포함)는 그대로 두어 결과가 없다.
                        noMaterial(item)
                    } else {
                        NONE.copy(result = LastReclassifyResult.ERROR)
                    }
                // 끝난(DONE) 작업이다. AI 가 기타를 찾았으면 결과가 없다. 오류로 끝난 기타는 실패한 작업이라 여기 오지 않는다.
                else ->
                    if (item.category == null) NONE.copy(result = LastReclassifyResult.NOT_FOUND) else NONE
            }
        }

        /** 재료가 없어 결과 없이 끝난 자동 분류. 카테고리를 그대로 두어 결과가 없다. 카테고리가 없으면(옛 앱이 남긴 것) 못 찾음이다. */
        private fun noMaterial(item: SavedItem): ReclassifyProgress =
            if (item.category == null) NONE.copy(result = LastReclassifyResult.NOT_FOUND) else NONE
    }
}
