package com.depromeet.checkout.api.web.auth

import com.depromeet.checkout.core.auth.IssuedTokens
import com.depromeet.checkout.core.auth.LoginResult
import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import java.time.Instant

data class KakaoLoginRequest(
    @Schema(description = "카카오가 리다이렉트 URI 로 넘겨준 인가 코드")
    @NotBlank
    val code: String,
    @Schema(
        description = "인가 코드를 받은 웹 콜백 주소. 인가 요청에 쓴 값과 같아야 하고, 서버 환경별 허용 목록에 글자 그대로 있어야 한다",
        example = "https://web.example.com/auth/kakao/callback",
    )
    @NotBlank
    val redirectUri: String,
)

data class AppleLoginRequest(
    @Schema(description = "애플이 콜백 주소로 넘겨준 인가 코드. 한 번만 쓸 수 있고 5분 안에 써야 한다")
    @NotBlank
    @Size(max = 2048)
    val code: String,
    @Schema(
        description = "인가 코드를 받은 웹 콜백 주소. 인가 요청에 쓴 값과 같아야 하고, 서버 환경별 허용 목록에 글자 그대로 있어야 한다",
        example = "https://web.example.com/auth/apple/callback",
    )
    @NotBlank
    @Size(max = 2048)
    val redirectUri: String,
    @Schema(
        description = "사용자 이름. 애플이 첫 로그인 때만 콜백으로 준다. 성과 이름을 한 줄로 합쳐 보내고, 없으면 뺀다. " +
            "첫 로그인이 실패하면 애플이 이름을 다시 주지 않으므로, 웹이 보관했다가 다음 로그인 요청에 다시 보낸다. " +
            "보내지 않으면 닉네임이 '회원'인 채로 가입된다",
        example = "홍길동",
    )
    @Size(max = 100)
    val name: String? = null,
)

/** 애플이 보내는 서버 알림. 필드 이름은 애플이 정한 것이다. */
data class AppleNotificationRequest(
    @Schema(description = "애플이 서명한 JWT")
    @NotBlank
    @Size(max = 10_000)
    val payload: String,
)

/**
 * 리프레시 토큰을 받는 요청. 토큰은 응답 본문으로 주고 요청 본문으로 받는다.
 * 웹이 httpOnly 쿠키를 원하면 이 요청과 [TokenResponse]·[LoginResponse] 의 리프레시 필드만 쿠키로 바꾼다.
 */
data class RefreshTokenRequest(
    @NotBlank
    val refreshToken: String,
)

data class LoginResponse(
    val memberId: Long,
    @Schema(description = "이번 로그인으로 가입했는지")
    val newMember: Boolean,
    @Schema(description = "참이면 약관 동의 화면을 띄우고 POST /api/v1/members/me/terms-agreements 를 부른다")
    val termsAgreementRequired: Boolean,
    val accessToken: String,
    val accessTokenExpiresAt: Instant,
    val refreshToken: String,
    val refreshTokenExpiresAt: Instant,
) {
    companion object {
        fun from(result: LoginResult) = LoginResponse(
            memberId = result.memberId,
            newMember = result.newMember,
            termsAgreementRequired = result.termsAgreementRequired,
            accessToken = result.tokens.accessToken,
            accessTokenExpiresAt = result.tokens.accessTokenExpiresAt,
            refreshToken = result.tokens.refreshToken,
            refreshTokenExpiresAt = result.tokens.refreshTokenExpiresAt,
        )
    }
}

data class TokenResponse(
    val accessToken: String,
    val accessTokenExpiresAt: Instant,
    val refreshToken: String,
    val refreshTokenExpiresAt: Instant,
) {
    companion object {
        fun from(tokens: IssuedTokens) = TokenResponse(
            accessToken = tokens.accessToken,
            accessTokenExpiresAt = tokens.accessTokenExpiresAt,
            refreshToken = tokens.refreshToken,
            refreshTokenExpiresAt = tokens.refreshTokenExpiresAt,
        )
    }
}
