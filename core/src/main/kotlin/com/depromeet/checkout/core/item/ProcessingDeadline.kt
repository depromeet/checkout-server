package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.job.JobStatus
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.link.Platform
import com.depromeet.checkout.core.member.Member
import java.time.Duration
import java.time.Instant

/**
 * 처음 정리 · 다시 정리는 요청하고 [limit] 안에 정리 완료가 되어야 한다. 넘으면 정리 실패(일시적 오류)다
 * (spec `be/api-import.md` 2절 `failReason`, PRD IMPORT-03). 값은 실행 모듈이 설정(`item.processing-deadline`)으로 채운다.
 *
 * 요청 시각은 정리 상태 카드의 `requestedAt` 과 같다(저장 · 다시 정리 · 다시 동의 이어 가기 · 멈춘 저장물 이어 가기). 차례를 기다린 시간과 벡터 단계도 센다.
 * 동의 철회로 멈춘 동안은 세지 않는다. 외부 AI 로 보낼 수 없는 회원이면 넘기지 않고, 요청한 뒤 다시 동의했으면 그때부터 센다
 * ([Member.aiTransferAllowedSince]).
 */
data class ProcessingDeadline(val limit: Duration) {
    init {
        require(!limit.isNegative && !limit.isZero) { "정리 마감 시간은 0 보다 길다" }
    }

    /** [requestedAt] 에 요청한 정리가 [now] 에 마감을 넘겼는가. [member] 는 저장물 주인이고, 없으면 넘기지 않는다. */
    fun isOver(requestedAt: Instant, member: Member?, now: Instant): Boolean {
        val aiTransferAllowedSince = member?.aiTransferAllowedSince() ?: return false
        return isOver(maxOf(requestedAt, aiTransferAllowedSince), now)
    }

    /** [requestedAt] 부터 동의를 줄곧 유지한 것을 이미 확인했을 때. 멈춘 동안이 없어 요청 시각부터 잰다. */
    fun isOver(requestedAt: Instant, now: Instant): Boolean = !now.isBefore(requestedAt.plus(limit))
}

/**
 * 정리 5분 마감 예약 작업이 정리 실패로 끝낸 저장물. 로그에 남긴다. 사용자가 저장한 내용(주소 · 메모)은 담지 않는다.
 * [nextJobIds] 는 정리 실패 직후 만든 메모 자동 분류 · 메모 벡터 작업이다. 커밋 뒤 서비스가 발행한다.
 */
data class DeadlineEnded(
    val savedItemId: Long,
    val platform: Platform,
    val stage: ProcessingStage,
    val nextJobIds: List<Long> = emptyList(),
)

/** 5분 마감 때 정리가 머물던 단계. 진행 중이던 작업으로 정한다. */
enum class ProcessingStage {
    /** 정리 작업이 차례를 기다리고 있었다. */
    WAITING,

    /** 정리 작업(수집 · 분석)이 실행 중이었다. */
    ANALYZING,

    /** 벡터 작업이 남아 있었다. */
    EMBEDDING,

    /** 진행 중인 작업이 없었다. 작업은 끝났는데 저장물이 정리 중에 남았다. */
    NO_JOB,
    ;

    companion object {
        fun of(active: List<ProcessingJob>): ProcessingStage = when {
            active.any { it.jobType == JobType.EMBED } -> EMBEDDING
            active.any { it.jobType == JobType.ANALYZE && it.status == JobStatus.RUNNING } -> ANALYZING
            active.any { it.jobType == JobType.ANALYZE } -> WAITING
            else -> NO_JOB
        }
    }
}
