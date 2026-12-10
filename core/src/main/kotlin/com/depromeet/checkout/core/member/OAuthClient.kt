package com.depromeet.checkout.core.member

/**
 * 소셜 로그인 제공자 연동. 제공자마다 구현을 하나씩 둔다.
 * 실패는 [AuthError.AUTH_REDIRECT_URI_NOT_ALLOWED](허용하지 않은 리다이렉트 URI), [AuthError.AUTH_INVALID_OAUTH_CODE](인가 코드 거절),
 * [AuthError.AUTH_OAUTH_RATE_LIMITED](제공자 호출 한도 초과), [AuthError.AUTH_OAUTH_UNAVAILABLE](그 밖의 연동 실패 · 앱 정보 오류)로 던진다.
 */
interface OAuthClient {
    val provider: AuthProvider

    /**
     * 인가 코드로 제공자 토큰을 받아 사용자 정보를 조회한다. [redirectUri] 는 인가 코드를 받은 웹 콜백 주소이고, 제공자와 교환할 때 그대로 싣는다.
     * 환경별 허용 목록에 글자 그대로 있는 주소만 쓰고, 없으면 제공자를 부르지 않고 거절한다.
     */
    fun fetchUser(authorizationCode: String, redirectUri: String): OAuthUser

    /**
     * 탈퇴할 때 제공자 계정과 앱의 연결을 끊는다. [providerUserId] 는 로그인 수단의 제공자 사용자 ID 다.
     * 이미 끊긴 계정이면 성공으로 본다. 호출 한도 초과는 [AuthError.AUTH_OAUTH_RATE_LIMITED], 그 밖의 실패는
     * [AuthError.AUTH_OAUTH_UNAVAILABLE] 로 던진다.
     */
    fun unlink(providerUserId: String)
}

/** 제공자가 알려 준 사용자. 닉네임과 이메일은 사용자가 제공에 동의하지 않으면 없다. */
data class OAuthUser(val provider: AuthProvider, val providerUserId: String, val nickname: String?, val email: String?)
