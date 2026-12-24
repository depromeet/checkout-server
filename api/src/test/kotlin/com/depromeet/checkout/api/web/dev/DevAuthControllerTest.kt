package com.depromeet.checkout.api.web.dev

import com.depromeet.checkout.api.config.SecurityConfig
import com.depromeet.checkout.api.web.common.AuthenticationErrorEntryPoint
import com.depromeet.checkout.api.web.common.TestJwt
import com.depromeet.checkout.core.auth.AuthService
import com.depromeet.checkout.core.auth.IssuedTokens
import com.depromeet.checkout.core.auth.LoginResult
import com.depromeet.checkout.core.auth.OAuthAuthorization
import com.depromeet.checkout.core.auth.TesterLoginService
import com.depromeet.checkout.core.member.AuthProvider
import jakarta.servlet.http.Cookie
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.mockito.BDDMockito.given
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.test.context.TestPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.request.RequestPostProcessor
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.web.util.UriComponentsBuilder
import java.net.URLDecoder
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@WebMvcTest(controllers = [DevAuthController::class])
@Import(
    SecurityConfig::class,
    DevConfig::class,
    AuthenticationErrorEntryPoint::class,
    TestJwt.DecoderConfig::class,
)
@TestPropertySource(properties = ["APPLE_WEB_CLIENT_ID=com.example.web", "KAKAO_CLIENT_ID=kakao-key"])
class DevAuthControllerTest {
    @Autowired
    private lateinit var mockMvc: MockMvc

    @MockitoBean
    private lateinit var authService: AuthService

    @MockitoBean
    private lateinit var testerLoginService: TesterLoginService

    @Test
    fun `토큰 없이 불러 테스트 회원의 토큰을 받는다`() {
        given(testerLoginService.login(2)).willReturn(RESULT)

        mockMvc.perform(post("/api/v1/dev/tokens").param("tester", "2"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.memberId").value(42))
            .andExpect(jsonPath("$.data.accessToken").value("access"))
    }

    @Test
    fun `번호를 비우고 만료된 토큰이 붙어 와도 공용 회원의 토큰을 준다`() {
        given(testerLoginService.login(null)).willReturn(RESULT)

        mockMvc.perform(post("/api/v1/dev/tokens").header("Authorization", "Bearer broken"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.accessToken").value("access"))
    }

    @Test
    fun `애플 로그인 시험은 이 서버의 콜백 주소로 애플 화면에 보낸다`() {
        val response = mockMvc.perform(get("https://dev-api.example.com/api/v1/dev/apple/login").with(HTTPS_PORT))
            .andExpect(status().isFound)
            .andReturn().response

        val uri = UriComponentsBuilder.fromUriString(response.getHeader("Location")!!).build()
        assertEquals("https://appleid.apple.com/auth/authorize", "${uri.scheme}://${uri.host}${uri.path}")
        val query = uri.queryParams.toSingleValueMap().mapValues { URLDecoder.decode(it.value, Charsets.UTF_8) }
        val state = query.getValue("state")
        assertEquals(
            mapOf(
                "client_id" to "com.example.web",
                "redirect_uri" to CALLBACK,
                "response_type" to "code",
                "response_mode" to "query",
                "state" to state,
            ),
            query,
        )
        val cookie = response.getHeader("Set-Cookie")!!
        assertTrue(cookie.startsWith("$STATE_COOKIE=$state;"), cookie)
        for (attribute in listOf("HttpOnly", "Secure", "SameSite=Lax", "Path=/api/v1/dev/apple")) {
            assertTrue(attribute in cookie, "$attribute 가 없다: $cookie")
        }
    }

    @Test
    fun `애플 콜백은 실제 애플 로그인으로 처리하고 토큰을 보여 준다`() {
        given(authService.login(AuthProvider.APPLE, OAuthAuthorization.Web("apple-code", CALLBACK))).willReturn(RESULT)

        mockMvc.perform(
            get("https://dev-api.example.com/api/v1/dev/apple/callback").with(HTTPS_PORT)
                .param("code", "apple-code").param("state", "s1").cookie(Cookie(STATE_COOKIE, "s1")),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.accessToken").value("access"))
    }

    @Test
    fun `카카오 로그인은 이 서버의 콜백 주소로 카카오 화면에 보낸다`() {
        val response = mockMvc.perform(get("https://dev-api.example.com/api/v1/dev/kakao/login").with(HTTPS_PORT))
            .andExpect(status().isFound)
            .andReturn().response

        val uri = UriComponentsBuilder.fromUriString(response.getHeader("Location")!!).build()
        assertEquals("https://kauth.kakao.com/oauth/authorize", "${uri.scheme}://${uri.host}${uri.path}")
        val query = uri.queryParams.toSingleValueMap().mapValues { URLDecoder.decode(it.value, Charsets.UTF_8) }
        val state = query.getValue("state")
        assertEquals(
            mapOf(
                "client_id" to "kakao-key",
                "redirect_uri" to KAKAO_CALLBACK,
                "response_type" to "code",
                "state" to state,
            ),
            query,
        )
        val cookie = response.getHeader("Set-Cookie")!!
        assertTrue(cookie.startsWith("$KAKAO_STATE_COOKIE=$state;"), cookie)
        for (attribute in listOf("HttpOnly", "Secure", "SameSite=Lax", "Path=/api/v1/dev/kakao")) {
            assertTrue(attribute in cookie, "$attribute 가 없다: $cookie")
        }
    }

    @Test
    fun `카카오 콜백은 실제 카카오 로그인으로 처리하고 토큰을 보여 준다`() {
        given(authService.login(AuthProvider.KAKAO, OAuthAuthorization.Web("kakao-code", KAKAO_CALLBACK)))
            .willReturn(RESULT)

        mockMvc.perform(
            get("https://dev-api.example.com/api/v1/dev/kakao/callback").with(HTTPS_PORT)
                .param("code", "kakao-code").param("state", "s1").cookie(Cookie(KAKAO_STATE_COOKIE, "s1")),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.memberId").value(42))
            .andExpect(jsonPath("$.data.accessToken").value("access"))
            .andExpect(jsonPath("$.data.refreshToken").value("refresh"))
    }

    @ParameterizedTest
    @CsvSource(
        "/api/v1/dev/apple/callback, $STATE_COOKIE, $KAKAO_STATE_COOKIE, user_cancelled_authorize",
        "/api/v1/dev/kakao/callback, $KAKAO_STATE_COOKIE, $STATE_COOKIE, access_denied",
    )
    fun `state 가 다르거나 없거나 취소하고 돌아오면 로그인하지 않고 400 으로 거절한다`(
        callback: String,
        cookieName: String,
        otherProviderCookie: String,
        cancelError: String,
    ) {
        val requests = listOf(
            get(callback).param("code", "c").param("state", "s2").cookie(Cookie(cookieName, "s1")),
            get(callback).param("code", "c").param("state", "s1"),
            get(callback).param("code", "c").param("state", "s1").cookie(Cookie(otherProviderCookie, "s1")),
            get(callback).param("code", "c").cookie(Cookie(cookieName, "s1")),
            get(callback).param("error", cancelError).param("state", "s1").cookie(Cookie(cookieName, "s1")),
        )

        for (request in requests) {
            mockMvc.perform(request)
                .andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.code").value("AUTH_INVALID_OAUTH_CODE"))
        }
        verifyNoInteractions(authService)
    }

    @Test
    fun `토큰 없이 여는 개발용 경로는 토큰 발급과 애플 · 카카오 로그인뿐이다`() {
        mockMvc.perform(post("/api/v1/dev/members/me/daily-limits/reset")).andExpect(status().isUnauthorized)
        mockMvc.perform(get("/api/v1/members/me")).andExpect(status().isUnauthorized)
    }

    companion object {
        private const val CALLBACK = "https://dev-api.example.com/api/v1/dev/apple/callback"
        private const val KAKAO_CALLBACK = "https://dev-api.example.com/api/v1/dev/kakao/callback"

        /** MockMvc 는 주소가 https 여도 포트를 80 으로 둔다. 실제 서버의 주소는 ForwardedHeadersTest 가 본다. */
        private val HTTPS_PORT = RequestPostProcessor { it.apply { serverPort = 443 } }
        private const val STATE_COOKIE = "checkout_dev_apple_state"
        private const val KAKAO_STATE_COOKIE = "checkout_dev_kakao_state"
        private val RESULT = LoginResult(
            memberId = 42,
            newMember = false,
            termsAgreementRequired = false,
            tokens = IssuedTokens(
                "access",
                Instant.parse("2026-12-23T03:30:00Z"),
                "refresh",
                Instant.parse("2027-01-06T03:00:00Z"),
            ),
        )
    }
}
