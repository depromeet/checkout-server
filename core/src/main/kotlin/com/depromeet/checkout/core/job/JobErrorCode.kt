package com.depromeet.checkout.core.job

/**
 * 처리 작업의 실패 코드. [name] 은 로그와 작업 기록에 남고 운영 경보 · 대시보드가 문자열로 조회한다(`.claude/rules/logging.md`).
 * [ProcessingJob.ERROR_CODE_MAX] 자 이하다. 다시 시도할지는 코드마다 하나로 정해, 작업을 실패시키는 곳에서 따로 적지 않는다.
 */
interface JobErrorCode {
    val name: String

    /** false 면 다시 해도 소용없는 실패(지운 저장물, 사용량 상한 등)로 바로 FAILED 가 된다. */
    val retryable: Boolean
}

/** 처리 작업 서비스 자신의 실패 코드. */
enum class JobServiceError(override val retryable: Boolean) : JobErrorCode {
    /** 작업 종류를 맡은 [JobHandler] 가 없다. */
    JOB_HANDLER_MISSING(retryable = false),

    /** [JobHandler] 가 [JobFailure] 가 아닌 예외를 던졌다. */
    JOB_UNEXPECTED_ERROR(retryable = true),
}
