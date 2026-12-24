package com.depromeet.checkout.core.auth

import com.depromeet.checkout.core.member.AuthProvider
import com.depromeet.checkout.core.member.MemberCredential
import com.depromeet.checkout.core.member.OAuthToken

/**
 * 소셜 로그인 제공자 연동. 제공자마다 구현을 하나씩 둔다.
 * 실패는 `AuthError.AUTH_REDIRECT_URI_NOT_ALLOWED`(허용하지 않은 리다이렉트 URI), `AuthError.AUTH_INVALID_OAUTH_CODE`(인가 코드 · 신원 토큰 거절),
 * `AuthError.AUTH_OAUTH_RATE_LIMITED`(제공자 호출 한도 초과), `AuthError.AUTH_OAUTH_UNAVAILABLE`(그 밖의 연동 실패 · 앱 정보 오류)로 던진다.
 */
interface OAuthClient {
    val provider: AuthProvider

    /**
     * [authorization] 으로 제공자에게서 사용자 정보를 조회한다.
     * 웹 로그인([OAuthAuthorization.Web])이면 인가 코드를 제공자 토큰으로 바꾸고, 이때 리다이렉트 URI 를 그대로 싣는다. 환경별 허용 목록에 글자 그대로 있는 주소만 쓰고,
     * 없으면 제공자를 부르지 않고 거절한다.
     */
    fun fetchUser(authorization: OAuthAuthorization): OAuthUser

    /**
     * 탈퇴할 때 제공자 계정과 앱의 연결을 끊는다. 무엇으로 끊는지(사용자 ID, 로그인할 때 받은 토큰)는 제공자마다 달라 로그인 수단을 통째로 받는다.
     * 이미 끊긴 계정이면 성공으로 본다. 호출 한도 초과는 `AuthError.AUTH_OAUTH_RATE_LIMITED`, 그 밖의 실패는
     * `AuthError.AUTH_OAUTH_UNAVAILABLE` 로 던진다. 실패했을 때 탈퇴를 멈출지는 [AuthService] 가 제공자마다 정한다.
     */
    fun unlink(credential: MemberCredential)
}

/**
 * 제공자가 알려 준 사용자. 닉네임과 이메일은 사용자가 제공에 동의하지 않으면 없다.
 * [oauthToken] 은 연결을 끊을 때 토큰이 필요한 제공자(애플)만 채운다. 있으면 로그인할 때마다 로그인 수단에 덮어쓴다.
 */
data class OAuthUser(
    val provider: AuthProvider,
    val providerUserId: String,
    val nickname: String?,
    val email: String?,
    val oauthToken: OAuthToken? = null,
)
