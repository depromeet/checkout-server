package com.depromeet.checkout.api.web.auth

import com.depromeet.checkout.api.config.SecurityConfig
import com.depromeet.checkout.api.web.common.AuthenticationErrorEntryPoint
import com.depromeet.checkout.api.web.common.TestJwt
import com.depromeet.checkout.core.auth.AuthService
import com.depromeet.checkout.core.auth.IssuedTokens
import com.depromeet.checkout.core.auth.LoginResult
import com.depromeet.checkout.core.auth.OAuthAuthorization
import com.depromeet.checkout.core.auth.TokenService
import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.member.AuthError
import com.depromeet.checkout.core.member.AuthProvider
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.BDDMockito.willThrow
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Instant

@WebMvcTest(controllers = [AuthController::class])
@Import(SecurityConfig::class, AuthenticationErrorEntryPoint::class, TestJwt.DecoderConfig::class)
class AuthControllerTest {
    @Autowired
    private lateinit var mockMvc: MockMvc

    @MockitoBean
    private lateinit var authService: AuthService

    @MockitoBean
    private lateinit var tokenService: TokenService

    @Test
    fun `카카오 인가 코드로 로그인하면 토큰과 약관 동의 필요 여부를 준다`() {
        given(authService.login(AuthProvider.KAKAO, OAuthAuthorization.Web("kakao-code", REDIRECT_URI)))
            .willReturn(LoginResult(memberId = 42, newMember = true, termsAgreementRequired = true, tokens = TOKENS))

        mockMvc
            .perform(json(post("/api/v1/auth/kakao/login"), """{"code":"kakao-code","redirectUri":"$REDIRECT_URI"}"""))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.memberId").value(42))
            .andExpect(jsonPath("$.data.newMember").value(true))
            .andExpect(jsonPath("$.data.termsAgreementRequired").value(true))
            .andExpect(jsonPath("$.data.accessToken").value("access"))
            .andExpect(jsonPath("$.data.accessTokenExpiresAt").value("2026-11-21T03:30:00Z"))
            .andExpect(jsonPath("$.data.refreshToken").value("refresh"))
            .andExpect(jsonPath("$.data.refreshTokenExpiresAt").value("2026-12-05T03:00:00Z"))
    }

    @Test
    fun `인가 코드가 비어 있으면 400 으로 응답한다`() {
        mockMvc
            .perform(json(post("/api/v1/auth/kakao/login"), """{"code":" ","redirectUri":"$REDIRECT_URI"}"""))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
    }

    @Test
    fun `리다이렉트 URI 가 없거나 비어 있으면 400 INVALID_INPUT 으로 응답한다`() {
        for (body in listOf("""{"code":"kakao-code"}""", """{"code":"kakao-code","redirectUri":" "}""")) {
            mockMvc
                .perform(json(post("/api/v1/auth/kakao/login"), body))
                .andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
        }
        verifyNoInteractions(authService)
    }

    @Test
    fun `허용하지 않은 리다이렉트 URI 면 400 AUTH_REDIRECT_URI_NOT_ALLOWED 로 응답한다`() {
        given(
            authService.login(AuthProvider.KAKAO, OAuthAuthorization.Web("kakao-code", "https://evil.example.com/cb")),
        )
            .willThrow(AppException(AuthError.AUTH_REDIRECT_URI_NOT_ALLOWED, "test"))

        mockMvc
            .perform(
                json(
                    post("/api/v1/auth/kakao/login"),
                    """{"code":"kakao-code","redirectUri":"https://evil.example.com/cb"}""",
                ),
            )
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("AUTH_REDIRECT_URI_NOT_ALLOWED"))
    }

    @Test
    fun `카카오가 인가 코드를 거절하면 400 AUTH_INVALID_OAUTH_CODE 로 응답한다`() {
        given(authService.login(AuthProvider.KAKAO, OAuthAuthorization.Web("used-code", REDIRECT_URI)))
            .willThrow(AppException(AuthError.AUTH_INVALID_OAUTH_CODE, "test"))

        mockMvc
            .perform(json(post("/api/v1/auth/kakao/login"), """{"code":"used-code","redirectUri":"$REDIRECT_URI"}"""))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("AUTH_INVALID_OAUTH_CODE"))
    }

    @Test
    fun `카카오 호출 한도를 넘거나 카카오에 닿지 못하면 503 으로 응답한다`() {
        for (code in listOf(AuthError.AUTH_OAUTH_RATE_LIMITED, AuthError.AUTH_OAUTH_UNAVAILABLE)) {
            willThrow(
                AppException(code, "test"),
            ).given(authService).login(AuthProvider.KAKAO, OAuthAuthorization.Web("kakao-code", REDIRECT_URI))

            mockMvc
                .perform(
                    json(post("/api/v1/auth/kakao/login"), """{"code":"kakao-code","redirectUri":"$REDIRECT_URI"}"""),
                )
                .andExpect(status().isServiceUnavailable)
                .andExpect(jsonPath("$.code").value(code.name))
        }
    }

    @Test
    fun `애플 로그인은 인가 코드와 콜백 주소와 이름을 넘긴다`() {
        given(authService.login(AuthProvider.APPLE, OAuthAuthorization.Web("apple-code", APPLE_REDIRECT_URI, "홍길동")))
            .willReturn(LoginResult(memberId = 42, newMember = true, termsAgreementRequired = true, tokens = TOKENS))

        mockMvc
            .perform(
                json(
                    post("/api/v1/auth/apple/login"),
                    """{"code":"apple-code","redirectUri":"$APPLE_REDIRECT_URI","name":"홍길동"}""",
                ),
            )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.memberId").value(42))
    }

    @Test
    fun `애플 로그인에 이름이 없어도 받는다`() {
        given(authService.login(AuthProvider.APPLE, OAuthAuthorization.Web("apple-code", APPLE_REDIRECT_URI)))
            .willReturn(LoginResult(memberId = 42, newMember = false, termsAgreementRequired = false, tokens = TOKENS))

        mockMvc
            .perform(
                json(post("/api/v1/auth/apple/login"), """{"code":"apple-code","redirectUri":"$APPLE_REDIRECT_URI"}"""),
            )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.accessToken").value("access"))
    }

    @Test
    fun `애플 로그인의 인가 코드나 콜백 주소가 비어 있으면 400 INVALID_INPUT 으로 응답한다`() {
        val bodies = listOf(
            """{"code":" ","redirectUri":"$APPLE_REDIRECT_URI"}""",
            """{"redirectUri":"$APPLE_REDIRECT_URI"}""",
            """{"code":"apple-code"}""",
            """{"code":"apple-code","redirectUri":" "}""",
        )
        for (body in bodies) {
            mockMvc
                .perform(json(post("/api/v1/auth/apple/login"), body))
                .andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
        }
        verifyNoInteractions(authService)
    }

    @Test
    fun `애플 요청 값이 길이 상한을 넘으면 400 INVALID_INPUT 으로 응답한다`() {
        val login = "/api/v1/auth/apple/login"
        val uri = APPLE_REDIRECT_URI
        val requests = listOf(
            login to """{"code":"${"a".repeat(2049)}","redirectUri":"$uri"}""",
            login to """{"code":"apple-code","redirectUri":"${"a".repeat(2049)}"}""",
            login to """{"code":"apple-code","redirectUri":"$uri","name":"${"가".repeat(101)}"}""",
            "/api/v1/auth/apple/notifications" to """{"payload":"${"a".repeat(10_001)}"}""",
        )
        for ((path, body) in requests) {
            mockMvc
                .perform(json(post(path), body))
                .andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
        }
        verifyNoInteractions(authService)
    }

    @Test
    fun `애플 서버 알림의 내용이 비어 있으면 400 INVALID_INPUT 으로 응답한다`() {
        mockMvc
            .perform(json(post("/api/v1/auth/apple/notifications"), """{"payload":" "}"""))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("INVALID_INPUT"))

        verifyNoInteractions(authService)
    }

    @Test
    fun `애플 서버 알림은 토큰 없이 받아 서명된 내용을 넘기고 200 으로 응답한다`() {
        mockMvc
            .perform(json(post("/api/v1/auth/apple/notifications"), """{"payload":"signed-jwt"}"""))
            .andExpect(status().isOk)

        verify(authService).receiveAppleNotification("signed-jwt")
    }

    @Test
    fun `애플 서명이 아닌 알림이면 400 으로 응답한다`() {
        willThrow(AppException(AuthError.AUTH_INVALID_OAUTH_CODE, "test"))
            .given(authService).receiveAppleNotification("forged")

        mockMvc
            .perform(json(post("/api/v1/auth/apple/notifications"), """{"payload":"forged"}"""))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("AUTH_INVALID_OAUTH_CODE"))
    }

    @Test
    fun `리프레시 토큰으로 재발급하면 새 토큰 쌍을 준다`() {
        given(tokenService.reissue("old-refresh")).willReturn(TOKENS)

        mockMvc
            .perform(json(post("/api/v1/auth/reissue"), """{"refreshToken":"old-refresh"}"""))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.accessToken").value("access"))
            .andExpect(jsonPath("$.data.accessTokenExpiresAt").value("2026-11-21T03:30:00Z"))
            .andExpect(jsonPath("$.data.refreshToken").value("refresh"))
            .andExpect(jsonPath("$.data.refreshTokenExpiresAt").value("2026-12-05T03:00:00Z"))
    }

    @Test
    fun `쓸 수 없는 리프레시 토큰이면 401 AUTH_INVALID_REFRESH_TOKEN 으로 응답한다`() {
        given(tokenService.reissue("revoked")).willThrow(AppException(AuthError.AUTH_INVALID_REFRESH_TOKEN, "test"))

        mockMvc
            .perform(json(post("/api/v1/auth/reissue"), """{"refreshToken":"revoked"}"""))
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.code").value("AUTH_INVALID_REFRESH_TOKEN"))
    }

    @Test
    fun `웹 리프레시 토큰을 보내면 액세스 토큰 없이도 공유 시트 세션의 토큰 쌍을 준다`() {
        given(tokenService.issueShareSession("web-refresh")).willReturn(TOKENS)

        mockMvc
            .perform(json(post("/api/v1/auth/share-session"), """{"refreshToken":"web-refresh"}"""))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.accessToken").value("access"))
            .andExpect(jsonPath("$.data.accessTokenExpiresAt").value("2026-11-21T03:30:00Z"))
            .andExpect(jsonPath("$.data.refreshToken").value("refresh"))
            .andExpect(jsonPath("$.data.refreshTokenExpiresAt").value("2026-12-05T03:00:00Z"))
            .andExpect(jsonPath("$.data.memberId").doesNotExist())
    }

    @Test
    fun `공유 시트 세션 발급에 쓸 수 없는 토큰이면 401, 토큰이 없거나 비어 있으면 400 으로 응답한다`() {
        given(tokenService.issueShareSession("revoked"))
            .willThrow(AppException(AuthError.AUTH_INVALID_REFRESH_TOKEN, "test"))

        mockMvc
            .perform(json(post("/api/v1/auth/share-session"), """{"refreshToken":"revoked"}"""))
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.code").value("AUTH_INVALID_REFRESH_TOKEN"))
        for (body in listOf("{}", """{"refreshToken":""}""")) {
            mockMvc
                .perform(json(post("/api/v1/auth/share-session"), body))
                .andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
        }
    }

    @Test
    fun `로그아웃하면 리프레시 토큰을 폐기하고 204 로 응답한다`() {
        mockMvc
            .perform(json(post("/api/v1/auth/logout"), """{"refreshToken":"refresh"}"""))
            .andExpect(status().isNoContent)

        verify(tokenService).logout("refresh")
    }

    private fun json(
        request: org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder,
        body: String,
    ) = request.contentType(MediaType.APPLICATION_JSON).content(body)

    companion object {
        private const val REDIRECT_URI = "https://web.example.com/auth/kakao/callback"
        private const val APPLE_REDIRECT_URI = "https://web.example.com/auth/apple/callback"
        private val TOKENS = IssuedTokens(
            accessToken = "access",
            accessTokenExpiresAt = Instant.parse("2026-11-21T03:30:00Z"),
            refreshToken = "refresh",
            refreshTokenExpiresAt = Instant.parse("2026-12-05T03:00:00Z"),
        )
    }
}
