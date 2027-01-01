package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.job.JobErrorCode
import com.depromeet.checkout.core.job.JobFailure
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.link.LinkError
import com.depromeet.checkout.core.llm.LlmError
import com.depromeet.checkout.core.member.MemberConsentService
import org.slf4j.Logger

/**
 * 저장물이 정하는 처리 작업 실패 코드. 운영 경보가 값을 문자열로 조회한다(`.claude/rules/logging.md`).
 * 외부 오류로 끝난 작업의 코드는 [LinkError] · [LlmError] 의 이름이라 여기에 다시 적지 않고,
 * 다시 시도할지만 [asJobError] 가 정한다.
 */
enum class ItemJobError(override val retryable: Boolean) : JobErrorCode {
    ITEM_DELETED(retryable = false),

    /** 결과를 저장하기 전에 저장물이 바뀌었다. 다시 실행해 새로 읽는다. */
    ITEM_VERSION_CONFLICT(retryable = true),

    /** 외부 AI 로 보낼 수 없는 회원의 재분류 작업. 결과 없이 끝난다(spec `be/api-collection.md` S-9). */
    RECLASSIFY_WITHDRAWN(retryable = false),

    /** 메모를 다시 고쳤거나(S-6) 다시 정리를 받아(I-3) 끝낸 메모 자동 분류 작업. 결과 없이 끝난 것이고 오류가 아니다. */
    MEMO_CLASSIFY_SUPERSEDED(retryable = false),

    /**
     * 메모를 써서 시작한 분류([com.depromeet.checkout.core.job.JobReason.MEMO_WRITTEN])의 대상이 아닌 것. 메모를 지웠거나, 직접 골랐거나,
     * 이 앱이 메모로 분류하지 않는 정리 완료 저장물이다.
     * 결과 없이 끝난 것이고 오류가 아니다. 이 사유의 끝난(DONE) 작업은 다음 릴리스가 한 번 쓴 것으로 세므로 실패로 끝낸다.
     */
    MEMO_CLASSIFY_NO_RESULT(retryable = false),

    /**
     * 카테고리가 있는 정리 실패 저장물의 다시 정리를 요청한 뒤 외부 AI 전송 동의를 철회해 결과 없이 끝낸 정리 · 벡터 작업.
     * 저장물은 정리 실패 그대로 두고 다시 동의해도 이어 가지 않는다(PRD COMMON-03).
     */
    RETRY_WITHDRAWN(retryable = false),

    /** 요청하고 [ReclassifyTimeLimit.LIMIT] 이 지난 자동 분류 작업. 분류 중 오류다. */
    RECLASSIFY_TIME_LIMIT(retryable = false),

    /** 처음 정리 · 다시 정리를 요청하고 [ProcessingDeadline] 이 지나 정리 5분 마감 예약 작업이 끝낸 작업. */
    PROCESSING_TIME_LIMIT(retryable = false),
}

/** 외부 오류로 끝난 작업의 실패 코드. 이름은 외부 오류의 것 그대로다. */
private class ExternalJobError(override val name: String, override val retryable: Boolean) : JobErrorCode

/** 팀이 정한 사용량 상한은 다시 해도 소용없다. */
internal fun LlmError.asJobError(): JobErrorCode = ExternalJobError(
    name,
    retryable = when (this) {
        LlmError.LLM_LIMIT_EXCEEDED -> false
        LlmError.LLM_RATE_LIMITED, LlmError.LLM_UNAVAILABLE -> true
    },
)

/** 없는 글과 접근이 거절된 글은 다시 해도 소용없다. */
internal fun LinkError.asJobError(): JobErrorCode = ExternalJobError(
    name,
    retryable = when (this) {
        LinkError.LINK_NOT_FOUND, LinkError.LINK_BLOCKED -> false
        LinkError.LINK_RATE_LIMITED, LinkError.LINK_UNAVAILABLE -> true
    },
)

/** [call] 의 LLM 오류를 작업 실패로 바꾼다. 다른 예외는 그대로 던진다. */
internal inline fun <T> llmErrorAsJobFailure(call: () -> T): T = try {
    call()
} catch (e: AppException) {
    val error = e.errorCode as? LlmError ?: throw e
    throw JobFailure(error.asJobError(), cause = e)
}

/**
 * [call] 의 링크 수집 오류를 작업 실패로 바꾼다. 다른 예외는 그대로 던진다.
 * 수집기의 상세(상태 코드 · 오류 종류)는 작업 실패 상세로 넘겨 작업 기록에 남긴다. 상세에는 주소가 없다.
 */
internal inline fun <T> linkErrorAsJobFailure(call: () -> T): T = try {
    call()
} catch (e: AppException) {
    val error = e.errorCode as? LinkError ?: throw e
    throw JobFailure(error.asJobError(), detail = e.detail, cause = e)
}

/**
 * 컬렉션에 남긴 다시 정리를 요청한 뒤 지금까지 외부 AI 전송 동의를 줄곧 유지했는지 본다. 철회한 적이 있으면 다시 동의했어도
 * 결과 없이 끝낸다([ItemJobError.RETRY_WITHDRAWN]). 상세의 다시 정리 중([RetryProgress])과 같은 기준이다.
 * [log] 는 부르는 작업 수행 클래스의 것이다. 정리와 벡터 중 어느 작업이 끝났는지 로그에서 가른다.
 */
internal fun MemberConsentService.checkRetryConsent(job: ProcessingJob, memberId: Long, log: Logger) {
    if (!keptAiTransferConsent(memberId, job.createdAt, null)) {
        log.info("다시 정리를 요청한 뒤 철회해 결과 없이 끝낸다: jobId={}, savedItemId={}", job.id, job.savedItemId)
        throw JobFailure(ItemJobError.RETRY_WITHDRAWN)
    }
}
