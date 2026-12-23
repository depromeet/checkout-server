package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.job.JobFailure
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.link.LinkError
import com.depromeet.checkout.core.llm.LlmError
import com.depromeet.checkout.core.member.MemberConsentService
import org.slf4j.Logger

/**
 * 저장물이 정하는 처리 작업 실패 코드. 운영 경보가 값을 문자열로 조회한다(`.claude/rules/logging.md`).
 * 외부 오류로 끝난 작업의 코드는 [LinkError] · [LlmError] 의 이름이라 여기에 다시 적지 않는다.
 */
object ItemJobError {
    const val ITEM_DELETED = "ITEM_DELETED"
    const val ITEM_VERSION_CONFLICT = "ITEM_VERSION_CONFLICT"

    /** 외부 AI 로 보낼 수 없는 회원의 재분류 작업. 결과 없이 끝난다(spec `be/api-collection.md` S-9). */
    const val RECLASSIFY_WITHDRAWN = "RECLASSIFY_WITHDRAWN"

    /** 메모를 다시 고쳤거나(S-6) 다시 정리를 받아(I-3) 끝낸 메모 자동 분류 작업. 결과 없이 끝난 것이고 오류가 아니다. */
    const val MEMO_CLASSIFY_SUPERSEDED = "MEMO_CLASSIFY_SUPERSEDED"

    /**
     * 카테고리가 있는 정리 실패 저장물의 다시 정리를 요청한 뒤 외부 AI 전송 동의를 철회해 결과 없이 끝낸 정리 · 벡터 작업.
     * 저장물은 정리 실패 그대로 두고 다시 동의해도 이어 가지 않는다(PRD COMMON-03).
     */
    const val RETRY_WITHDRAWN = "RETRY_WITHDRAWN"

    /** 요청하고 [ReclassifyTimeLimit.LIMIT] 이 지난 자동 분류 작업. 분류 중 오류다. */
    const val RECLASSIFY_TIME_LIMIT = "RECLASSIFY_TIME_LIMIT"

    /** 처음 정리 · 다시 정리를 요청하고 [ProcessingDeadline] 이 지나 정리 5분 마감 예약 작업이 끝낸 작업. */
    const val PROCESSING_TIME_LIMIT = "PROCESSING_TIME_LIMIT"
}

/** [call] 의 LLM 오류를 작업 실패로 바꾼다. 팀이 정한 사용량 상한만 다시 시도하지 않는다. 다른 예외는 그대로 던진다. */
internal inline fun <T> llmErrorAsJobFailure(call: () -> T): T = try {
    call()
} catch (e: AppException) {
    val code = e.errorCode as? LlmError ?: throw e
    throw JobFailure(code.name, retryable = code != LlmError.LLM_LIMIT_EXCEEDED, cause = e)
}

/**
 * [call] 의 링크 수집 오류를 작업 실패로 바꾼다. 잠시 뒤 다시 하면 될 수 있는 것(요청 제한, 받을 수 없음)만 다시 시도한다.
 * 다른 예외는 그대로 던진다.
 * 수집기의 상세(상태 코드 · 오류 종류)는 작업 실패 상세로 넘겨 작업 기록에 남긴다. 상세에는 주소가 없다.
 */
internal inline fun <T> linkErrorAsJobFailure(call: () -> T): T = try {
    call()
} catch (e: AppException) {
    val code = e.errorCode as? LinkError ?: throw e
    val retryable = code == LinkError.LINK_RATE_LIMITED || code == LinkError.LINK_UNAVAILABLE
    throw JobFailure(code.name, retryable = retryable, detail = e.detail, cause = e)
}

/**
 * 컬렉션에 남긴 다시 정리를 요청한 뒤 지금까지 외부 AI 전송 동의를 줄곧 유지했는지 본다. 철회한 적이 있으면 다시 동의했어도
 * 결과 없이 끝낸다([ItemJobError.RETRY_WITHDRAWN]). 상세의 다시 정리 중([RetryProgress])과 같은 기준이다.
 * [log] 는 부르는 작업 수행 클래스의 것이다. 정리와 벡터 중 어느 작업이 끝났는지 로그에서 가른다.
 */
internal fun MemberConsentService.checkRetryConsent(job: ProcessingJob, memberId: Long, log: Logger) {
    if (!keptAiTransferConsent(memberId, job.createdAt, null)) {
        log.info("다시 정리를 요청한 뒤 철회해 결과 없이 끝낸다: jobId={}, savedItemId={}", job.id, job.savedItemId)
        throw JobFailure(ItemJobError.RETRY_WITHDRAWN, retryable = false)
    }
}
