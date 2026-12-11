package com.depromeet.checkout.core.common.error

/**
 * 에러의 분류. 도메인은 HTTP 를 모르고 이 분류만 정한다. HTTP 상태 코드는 api 가 이 분류를 보고 정한다.
 * 지금 쓰는 분류만 둔다. 외부 연동 실패 등은 그 기능이 생길 때 추가한다.
 */
enum class ErrorCategory {
    BAD_REQUEST,

    /** 인증이 없거나 쓸 수 없다(토큰 없음·위조·만료, 쓸 수 없는 리프레시 토큰). */
    UNAUTHORIZED,

    /** 인증은 됐지만 이 일을 할 수 없다(필수 약관 동의가 남음). */
    FORBIDDEN,
    NOT_FOUND,
    CONFLICT,

    /** 하루 한도를 다 썼다(저장 · 다시 정리 · 재분류). */
    TOO_MANY_REQUESTS,

    /** 외부 서비스가 호출 한도를 넘었다고 거절했다. 잠시 뒤 다시 하면 된다. 우리 장애가 아니라 ERROR 로 남기지 않는다. */
    UPSTREAM_RATE_LIMITED,

    /** 외부 서비스에 닿지 못했거나 외부 서비스가 실패했다(5xx · 응답 시간 초과 · 연결 실패 · 우리 설정 오류). 잠시 뒤 다시 할 수 있다. */
    SERVICE_UNAVAILABLE,
    INTERNAL,
}
