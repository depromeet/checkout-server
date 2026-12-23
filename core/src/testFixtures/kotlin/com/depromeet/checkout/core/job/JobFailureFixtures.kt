package com.depromeet.checkout.core.job

private class TestJobError(override val name: String, override val retryable: Boolean) : JobErrorCode

/** 코드 이름과 재시도 여부를 바로 정한 작업 실패. 기능의 실패 코드와 상관없이 작업 서비스 · 실패 처리를 볼 때 쓴다. */
@Suppress("ktlint:standard:function-naming")
fun JobFailure(errorCode: String, retryable: Boolean, detail: String? = null, cause: Throwable? = null): JobFailure =
    JobFailure(TestJobError(errorCode, retryable), detail, cause)
