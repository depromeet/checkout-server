package com.depromeet.checkout.api.web.auth

import com.depromeet.checkout.api.web.common.ApiResponse
import com.depromeet.checkout.core.auth.AuthService
import com.depromeet.checkout.core.auth.OAuthAuthorization
import com.depromeet.checkout.core.auth.TokenService
import com.depromeet.checkout.core.member.AuthProvider
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

/** 로그인·애플 서버 알림·재발급·공유 시트 세션 발급·로그아웃. 토큰 없이 부른다(SecurityConfig). */
@Tag(name = "인증")
@RestController
@RequestMapping("/api/v1/auth")
class AuthController(private val authService: AuthService, private val tokenService: TokenService) {
    @Operation(
        summary = "카카오 로그인",
        description = "카카오 인가 코드로 로그인한다. 처음 보는 카카오 계정이면 가입시킨다. " +
            "termsAgreementRequired 가 참이면 약관 동의를 받는다. redirectUri 가 서버의 허용 목록에 글자 그대로 없으면 " +
            "카카오를 부르지 않고 400 AUTH_REDIRECT_URI_NOT_ALLOWED. 인가 코드를 쓸 수 없으면 400 AUTH_INVALID_OAUTH_CODE. " +
            "카카오 호출 한도를 넘으면 503 AUTH_OAUTH_RATE_LIMITED, 카카오에 닿지 못했거나 카카오가 실패하면(서버 오류 · 응답 시간 초과 · 앱 정보 오류) " +
            "503 AUTH_OAUTH_UNAVAILABLE 이고, 둘 다 잠시 뒤 다시 로그인하면 된다.",
    )
    @PostMapping("/kakao/login")
    fun kakaoLogin(@Valid @RequestBody request: KakaoLoginRequest): ApiResponse<LoginResponse> = ApiResponse(
        LoginResponse.from(
            authService.login(AuthProvider.KAKAO, OAuthAuthorization.Web(request.code, request.redirectUri)),
        ),
    )

    @Operation(
        summary = "애플 로그인",
        description = "애플 인가 코드로 로그인한다. 처음 보는 애플 계정이면 가입시킨다. 응답은 카카오 로그인과 같다. " +
            "redirectUri 가 서버의 허용 목록에 글자 그대로 없으면 애플을 부르지 않고 400 AUTH_REDIRECT_URI_NOT_ALLOWED. " +
            "인가 코드를 쓸 수 없으면(만료 · 재사용) 400 AUTH_INVALID_OAUTH_CODE. " +
            "애플 호출 한도를 넘으면 503 AUTH_OAUTH_RATE_LIMITED, 애플에 닿지 못했거나 서버의 애플 설정이 잘못됐거나 " +
            "redirectUri 가 인가 코드를 받은 주소와 다르면 503 AUTH_OAUTH_UNAVAILABLE 이다. 인가 코드는 한 번만 쓸 수 있어, 실패하면 애플 로그인을 처음부터 다시 한다.",
    )
    @PostMapping("/apple/login")
    fun appleLogin(@Valid @RequestBody request: AppleLoginRequest): ApiResponse<LoginResponse> = ApiResponse(
        LoginResponse.from(
            authService.login(
                AuthProvider.APPLE,
                OAuthAuthorization.Web(request.code, request.redirectUri, request.name),
            ),
        ),
    )

    @Operation(
        summary = "애플 서버 알림",
        description = "애플 서버가 부른다. 웹 · 앱은 부르지 않는다. 사용자가 애플에서 연결만 끊으면 끊기 전에 한 로그인을 모두 로그아웃시키고, " +
            "애플 계정을 지우면 탈퇴시킨다. 탈퇴 사유는 남기지 않는다. " +
            "받으면 본문 없이 200 이다. 애플은 200 이 아니면 같은 알림을 다시 보낸다. " +
            "애플이 서명한 알림이 아니면 400 AUTH_INVALID_OAUTH_CODE.",
    )
    @PostMapping("/apple/notifications")
    fun appleNotification(@Valid @RequestBody request: AppleNotificationRequest) {
        authService.receiveAppleNotification(request.payload)
    }

    @Operation(
        summary = "토큰 재발급",
        description = "리프레시 토큰으로 새 액세스·리프레시 토큰을 받는다. 쓴 리프레시 토큰은 폐기된다. " +
            "쓸 수 없는 토큰(만료·로그아웃·탈취 감지로 지워짐·공유 시트 세션을 다시 발급해 지워짐·발급한 적 없음)이면 " +
            "401 AUTH_INVALID_REFRESH_TOKEN 이다. 웹은 다시 로그인하고, 공유 시트는 공유 시트 세션을 다시 발급받는다. " +
            "재발급에 이미 쓴 토큰이 30초(설정값) 안에 다시 오면 새 토큰 쌍을 주고, 지나서 오면 탈취로 보고 " +
            "그 토큰과 같은 로그인(같은 기기의 로그인 한 번)에서 이어진 리프레시 토큰을 모두 지운다. 다른 기기의 로그인은 그대로 둔다. " +
            "웹 토큰이면 거기서 발급한 공유 시트 세션도 지우고, 공유 시트 토큰이면 웹 로그인은 그대로 둔다. " +
            "탈퇴한 회원의 토큰이면 그 회원의 리프레시 토큰을 모두 지운다.",
    )
    @PostMapping("/reissue")
    fun reissue(@Valid @RequestBody request: RefreshTokenRequest): ApiResponse<TokenResponse> =
        ApiResponse(TokenResponse.from(tokenService.reissue(request.refreshToken)))

    @Operation(
        summary = "공유 시트 세션 발급",
        description = "앱 공유 시트가 쓸 토큰 쌍을 새로 준다. 웹의 리프레시 토큰을 보내고, 보낸 토큰은 폐기하지 않는다. " +
            "재발급으로 폐기된 웹 토큰도 30초(설정값) 안이면 받는다. 같은 웹 로그인으로 다시 발급하면 이전 공유 시트 세션은 지운다. " +
            "쓸 수 없는 토큰(만료·로그아웃·폐기된 지 30초가 지남·공유 시트 토큰·발급한 적 없음)이면 401 AUTH_INVALID_REFRESH_TOKEN 이고 " +
            "웹 로그인은 지우지 않는다. 받은 토큰의 재발급과 로그아웃은 웹과 같은 API 를 쓴다. " +
            "탈퇴한 회원의 토큰이면 그 회원의 리프레시 토큰을 모두 지운다.",
    )
    @PostMapping("/share-session")
    fun issueShareSession(@Valid @RequestBody request: RefreshTokenRequest): ApiResponse<TokenResponse> =
        ApiResponse(TokenResponse.from(tokenService.issueShareSession(request.refreshToken)))

    @Operation(
        summary = "로그아웃",
        description = "그 리프레시 토큰의 로그인을 지운다. 웹 토큰이면 거기서 발급한 공유 시트 세션도 지우고, " +
            "공유 시트 토큰이면 공유 시트 세션만 지운다. 다른 기기의 로그인은 그대로 둔다. 모르는 토큰이어도 204 다.",
    )
    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun logout(@Valid @RequestBody request: RefreshTokenRequest) {
        tokenService.logout(request.refreshToken)
    }
}
