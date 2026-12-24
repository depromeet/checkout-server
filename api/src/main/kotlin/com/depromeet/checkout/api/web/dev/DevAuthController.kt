package com.depromeet.checkout.api.web.dev

import com.depromeet.checkout.api.web.auth.LoginResponse
import com.depromeet.checkout.api.web.common.ApiResponse
import com.depromeet.checkout.core.auth.AuthService
import com.depromeet.checkout.core.auth.OAuthAuthorization
import com.depromeet.checkout.core.auth.TesterLoginService
import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.member.AuthError
import com.depromeet.checkout.core.member.AuthProvider
import io.swagger.v3.oas.annotations.Hidden
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Profile
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseCookie
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.CookieValue
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.servlet.support.ServletUriComponentsBuilder
import org.springframework.web.util.UriComponentsBuilder
import java.net.URI
import java.time.Duration
import java.util.UUID

/** 개발용 토큰 발급. 토큰 없이 부른다(DevConfig). 운영(prod)에서는 빈을 만들지 않아 경로가 없다. */
@Profile("!prod")
@Tag(name = DevConfig.DEV_TAG)
@RestController
@RequestMapping("/api/v1/dev")
class DevAuthController(
    private val testerLoginService: TesterLoginService,
    private val authService: AuthService,
    @Value("\${APPLE_WEB_CLIENT_ID:}") private val appleClientId: String,
    @Value("\${KAKAO_CLIENT_ID:}") private val kakaoClientId: String,
) {
    @Operation(
        summary = "테스트 토큰 발급 (개발용)",
        description = "소셜 로그인 없이 테스트 회원의 토큰을 받는다. 번호마다 다른 회원이고, 비우면 공용 회원이다. " +
            "회원이 없으면 약관에 모두 동의한 상태로 만든다. 저장물과 채팅은 계속 남고, 탈퇴하면 다음 발급 때 새 회원이 된다. " +
            "이 서버는 누구나 부를 수 있으니 개인정보를 저장하지 않는다.",
    )
    @PostMapping("/tokens")
    fun issueToken(
        @Parameter(
            description = "테스트 회원 번호",
            schema = Schema(type = "integer", allowableValues = ["1", "2", "3", "4", "5"]),
        )
        @RequestParam(required = false)
        tester: Int?,
    ): ApiResponse<LoginResponse> = ApiResponse(LoginResponse.from(testerLoginService.login(tester)))

    /** 애플 로그인 화면으로 보낸다. 화면을 옮겨야 해서 Swagger 의 실행 버튼이 아니라 링크로 연다. */
    @Hidden
    @GetMapping("/apple/login")
    fun appleLogin(): ResponseEntity<Unit> {
        if (appleClientId.isBlank()) {
            throw AppException(AuthError.AUTH_OAUTH_UNAVAILABLE, "애플 로그인 값이 비어 있다(APPLE_WEB_CLIENT_ID)")
        }
        val state = newState()
        // 이름 · 이메일(scope)을 요청하지 않는다. 요청하면 애플이 콜백을 POST 로만 보낸다.
        val location = UriComponentsBuilder.fromUriString("https://appleid.apple.com/auth/authorize")
            .queryParam("client_id", "{clientId}")
            .queryParam("redirect_uri", "{redirectUri}")
            .queryParam("response_type", "code")
            .queryParam("response_mode", "query")
            .queryParam("state", "{state}")
            .encode()
            .buildAndExpand(appleClientId, callbackUri(APPLE_PATH), state)
            .toUri()
        return redirectWithState(location, APPLE_STATE_COOKIE, APPLE_PATH, state)
    }

    /** 애플에서 돌아온 인가 코드로 실제 애플 로그인을 한다. */
    @Hidden
    @GetMapping("/apple/callback")
    fun appleCallback(
        @RequestParam(required = false) code: String?,
        @RequestParam(required = false) state: String?,
        @CookieValue(name = APPLE_STATE_COOKIE, required = false) expectedState: String?,
    ): ApiResponse<LoginResponse> = login(AuthProvider.APPLE, APPLE_PATH, code, state, expectedState)

    /** 카카오 로그인 화면으로 보낸다. 애플처럼 링크로 연다. */
    @Hidden
    @GetMapping("/kakao/login")
    fun kakaoLogin(): ResponseEntity<Unit> {
        if (kakaoClientId.isBlank()) {
            throw AppException(AuthError.AUTH_OAUTH_UNAVAILABLE, "카카오 로그인 값이 비어 있다(KAKAO_CLIENT_ID)")
        }
        val state = newState()
        val location = UriComponentsBuilder.fromUriString("https://kauth.kakao.com/oauth/authorize")
            .queryParam("client_id", "{clientId}")
            .queryParam("redirect_uri", "{redirectUri}")
            .queryParam("response_type", "code")
            .queryParam("state", "{state}")
            .encode()
            .buildAndExpand(kakaoClientId, callbackUri(KAKAO_PATH), state)
            .toUri()
        return redirectWithState(location, KAKAO_STATE_COOKIE, KAKAO_PATH, state)
    }

    /** 카카오에서 돌아온 인가 코드로 실제 카카오 로그인을 한다. */
    @Hidden
    @GetMapping("/kakao/callback")
    fun kakaoCallback(
        @RequestParam(required = false) code: String?,
        @RequestParam(required = false) state: String?,
        @CookieValue(name = KAKAO_STATE_COOKIE, required = false) expectedState: String?,
    ): ApiResponse<LoginResponse> = login(AuthProvider.KAKAO, KAKAO_PATH, code, state, expectedState)

    private fun newState(): String = UUID.randomUUID().toString()

    /** 콜백에서 확인할 state 를 그 제공자의 경로에만 오는 쿠키에 남기고 로그인 화면으로 보낸다. */
    private fun redirectWithState(
        location: URI,
        cookieName: String,
        providerPath: String,
        state: String,
    ): ResponseEntity<Unit> {
        val cookie = ResponseCookie.from(cookieName, state)
            .httpOnly(true)
            .secure(true)
            .sameSite("Lax")
            .path(providerPath)
            .maxAge(Duration.ofMinutes(10))
            .build()
        return ResponseEntity.status(HttpStatus.FOUND)
            .location(location)
            .header(HttpHeaders.SET_COOKIE, cookie.toString())
            .build()
    }

    /** 이 브라우저가 시작한 로그인인지 state 로 확인한 뒤 로그인한다. 취소하고 돌아오면 인가 코드가 없다. */
    private fun login(
        provider: AuthProvider,
        providerPath: String,
        code: String?,
        state: String?,
        expectedState: String?,
    ): ApiResponse<LoginResponse> {
        if (code.isNullOrBlank() || state.isNullOrBlank() || state != expectedState) {
            throw AppException(
                AuthError.AUTH_INVALID_OAUTH_CODE,
                "개발용 소셜 로그인의 인가 코드가 없거나 state 가 다르다: provider=$provider",
            )
        }
        return ApiResponse(
            LoginResponse.from(authService.login(provider, OAuthAuthorization.Web(code, callbackUri(providerPath)))),
        )
    }

    /** 제공자 콘솔과 허용 목록(APPLE_ALLOWED_REDIRECT_URIS, KAKAO_ALLOWED_REDIRECT_URIS)에 글자 그대로 있어야 한다. */
    private fun callbackUri(providerPath: String): String =
        ServletUriComponentsBuilder.fromCurrentContextPath().path("$providerPath/callback").toUriString()

    companion object {
        private const val APPLE_PATH = "/api/v1/dev/apple"
        private const val KAKAO_PATH = "/api/v1/dev/kakao"
        private const val APPLE_STATE_COOKIE = "checkout_dev_apple_state"
        private const val KAKAO_STATE_COOKIE = "checkout_dev_kakao_state"
    }
}
