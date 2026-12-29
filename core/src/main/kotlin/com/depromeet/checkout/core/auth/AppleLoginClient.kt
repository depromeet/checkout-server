package com.depromeet.checkout.core.auth

import com.depromeet.checkout.core.member.AuthError
import java.time.Instant

/** 애플 연동. 로그인과 연결 끊기에 더해 애플이 보내는 서버 알림을 읽는다. */
interface AppleLoginClient : OAuthClient {
    /** 애플 서명을 확인하고 알림을 읽는다. 서명 · 발급자 · 받는 앱이 다르면 [AuthError.AUTH_INVALID_OAUTH_CODE] 로 던진다. */
    fun readNotification(payload: String): AppleNotification
}

/** [occurredAt] 은 사용자가 애플에서 연결을 끊는 등 일이 생긴 시각이다. 알림에 없거나 읽을 수 없으면 null 이다. */
data class AppleNotification(
    val type: AppleNotificationType,
    val providerUserId: String,
    val occurredAt: Instant? = null,
)

enum class AppleNotificationType {
    /** 사용자가 애플 계정 설정에서 우리 앱 사용을 중단했다. */
    CONSENT_REVOKED,

    /** 사용자가 애플 계정을 지웠다. */
    ACCOUNT_DELETED,

    /** 가린 이메일로 온 메일의 전달을 켜거나 껐다. */
    EMAIL_CHANGED,

    /** 우리가 모르는 종류. 애플이 종류를 더해도 실패하지 않고 무시한다. */
    UNKNOWN,
}
