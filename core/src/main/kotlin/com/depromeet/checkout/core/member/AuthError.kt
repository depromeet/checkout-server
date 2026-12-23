package com.depromeet.checkout.core.member

import com.depromeet.checkout.core.common.error.ErrorCategory
import com.depromeet.checkout.core.common.error.ErrorCode

enum class AuthError(override val message: String, override val category: ErrorCategory) : ErrorCode {
    AUTH_REDIRECT_URI_NOT_ALLOWED("허용하지 않은 로그인 주소입니다.", ErrorCategory.BAD_REQUEST),
    AUTH_INVALID_OAUTH_CODE("로그인 정보가 올바르지 않습니다. 다시 로그인해 주세요.", ErrorCategory.BAD_REQUEST),

    /** 규격만 있고 아직 구현하지 않은 로그인 제공자(애플). 장애가 아니라 경보에 잡히지 않게 400 으로 둔다. */
    AUTH_PROVIDER_NOT_SUPPORTED("아직 지원하지 않는 로그인 방식입니다.", ErrorCategory.BAD_REQUEST),

    /** 로그인 제공자에 닿지 못했거나 제공자가 실패했다(5xx · 응답 시간 초과 · 빈 응답 · 앱 정보 오류). */
    AUTH_OAUTH_UNAVAILABLE("로그인 서비스에 연결할 수 없습니다. 잠시 후 다시 시도해 주세요.", ErrorCategory.SERVICE_UNAVAILABLE),

    /** 로그인 제공자의 호출 한도 초과(429). 다른 연동 실패와 구분해 재시도 판단에 쓴다. 토큰 발급과 탈퇴의 연결 끊기가 구분한다. */
    AUTH_OAUTH_RATE_LIMITED("요청이 많아 잠시 처리할 수 없습니다. 잠시 후 다시 시도해 주세요.", ErrorCategory.UPSTREAM_RATE_LIMITED),
    AUTH_UNAUTHORIZED("로그인이 필요합니다.", ErrorCategory.UNAUTHORIZED),
    AUTH_TOKEN_EXPIRED("로그인 시간이 지났습니다.", ErrorCategory.UNAUTHORIZED),
    AUTH_INVALID_REFRESH_TOKEN("로그인이 만료되었습니다. 다시 로그인해 주세요.", ErrorCategory.UNAUTHORIZED),
    AUTH_REQUIRED_TERMS_NOT_AGREED("필수 약관에 모두 동의해야 합니다.", ErrorCategory.BAD_REQUEST),

    /** 외부 AI 로 보내는 기능(채팅 질문 · 다시 묻기)을 필수 약관 동의 없이 부름. 이름은 be/api-chat.md 그대로다. */
    AUTH_TERMS_AGREEMENT_REQUIRED("약관에 동의해야 쓸 수 있습니다.", ErrorCategory.FORBIDDEN),
}
