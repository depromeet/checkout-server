package com.depromeet.checkout.infra.external.kakao

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.member.AuthError
import com.depromeet.checkout.core.member.AuthProvider
import com.depromeet.checkout.core.member.MemberCredential
import com.depromeet.checkout.core.member.OAuthAuthorization
import com.depromeet.checkout.core.member.OAuthUser
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@ExtendWith(OutputCaptureExtension::class)
class KakaoOAuthClientTest {
    private val server = MockWebServer()
    private lateinit var client: KakaoOAuthClient

    @BeforeEach
    fun setUp() {
        server.start()
        // 응답 타임아웃은 본문을 다 읽을 때까지 걸린다. 첫 호출의 JSON 변환기 초기화가 느린 CI 에서도 넘지 않게 넉넉히 둔다.
        client = clientWithReadTimeout(Duration.ofSeconds(5))
    }

    private fun clientWithReadTimeout(readTimeout: Duration, adminKey: String = ADMIN_KEY): KakaoOAuthClient {
        val baseUrl = server.url("/").toString().removeSuffix("/")
        return KakaoOAuthClient(
            KakaoProperties(
                clientId = "test-client-id",
                clientSecret = "test-client-secret",
                adminKey = adminKey,
                allowedRedirectUris = listOf(REDIRECT_URI, LOCAL_REDIRECT_URI),
                authBaseUrl = baseUrl,
                apiBaseUrl = baseUrl,
                connectTimeout = Duration.ofMillis(500),
                readTimeout = readTimeout,
            ),
        )
    }

    @AfterEach
    fun tearDown() {
        server.close()
    }

    @Test
    fun `인가 코드로 카카오 사용자 정보를 가져온다`() {
        server.enqueue(json(200, """{"access_token":"kakao-access","token_type":"bearer","expires_in":21599}"""))
        server.enqueue(
            json(
                200,
                """{"id":4012345678,"kakao_account":{"profile":{"nickname":"나현"},"email":"user@example.com"}}""",
            ),
        )

        val user = client.fetchUser(OAuthAuthorization.Web("auth-code", REDIRECT_URI))

        assertEquals(OAuthUser(AuthProvider.KAKAO, "4012345678", "나현", "user@example.com"), user)
    }

    @Test
    fun `토큰 요청에 인가 코드와 앱 정보를 담고 사용자 조회에 받은 토큰을 쓴다`() {
        server.enqueue(json(200, """{"access_token":"kakao-access","token_type":"bearer","expires_in":21599}"""))
        server.enqueue(json(200, """{"id":1}"""))

        client.fetchUser(OAuthAuthorization.Web("auth-code", REDIRECT_URI))

        val tokenRequest = server.takeRequest()
        assertEquals("POST", tokenRequest.method)
        assertEquals("/oauth/token", tokenRequest.url.encodedPath)
        assertEquals(
            mapOf(
                "grant_type" to "authorization_code",
                "client_id" to "test-client-id",
                "client_secret" to "test-client-secret",
                "redirect_uri" to REDIRECT_URI,
                "code" to "auth-code",
            ),
            formOf(tokenRequest.body!!.utf8()),
        )
        val userRequest = server.takeRequest()
        assertEquals("GET", userRequest.method)
        assertEquals("/v2/user/me", userRequest.url.encodedPath)
        assertEquals("Bearer kakao-access", userRequest.headers["Authorization"])
    }

    @Test
    fun `동의하지 않은 닉네임과 이메일은 비워 둔다`() {
        server.enqueue(json(200, """{"access_token":"kakao-access","token_type":"bearer","expires_in":21599}"""))
        server.enqueue(json(200, """{"id":4012345678,"kakao_account":{}}"""))

        val user = client.fetchUser(OAuthAuthorization.Web("auth-code", REDIRECT_URI))

        assertNull(user.nickname)
        assertNull(user.email)
    }

    @Test
    fun `카카오가 인가 코드를 거절하면 잘못된 인가 코드로 실패하고 상세에 카카오 오류 종류와 코드를 담는다`() {
        server.enqueue(
            json(
                400,
                """{"error":"invalid_grant","error_description":"authorization code not found","error_code":"KOE320"}""",
            ),
        )

        val error =
            assertFailsWith<AppException> { client.fetchUser(OAuthAuthorization.Web("used-code", REDIRECT_URI)) }

        assertEquals(AuthError.AUTH_INVALID_OAUTH_CODE, error.errorCode)
        assertEquals(
            "카카오가 인가 코드를 거절했다: step=토큰 발급, status=400, vendorType=invalid_grant, vendorCode=KOE320",
            error.detail,
        )
    }

    @Test
    fun `토큰 발급 호출 한도를 넘으면 인가 코드 탓으로 돌리지 않고 호출 한도 초과로 바꾼다`() {
        server.enqueue(json(429, """{"error":"rate_limit_exceeded","error_code":"KOE009"}"""))

        val error =
            assertFailsWith<AppException> { client.fetchUser(OAuthAuthorization.Web("auth-code", REDIRECT_URI)) }

        assertEquals(AuthError.AUTH_OAUTH_RATE_LIMITED, error.errorCode)
        assertEquals(
            "카카오 호출 한도를 넘었다: step=토큰 발급, status=429, vendorType=rate_limit_exceeded, vendorCode=KOE009",
            error.detail,
        )
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `토큰 발급은 됐는데 사용자 조회 호출 한도를 넘으면 호출 한도 초과로 바꾼다`(output: CapturedOutput) {
        server.enqueue(json(200, """{"access_token":"kakao-access-marker"}"""))
        server.enqueue(json(429, """{"msg":"API limit has been exceeded.","code":-10}"""))

        val error =
            assertFailsWith<AppException> { client.fetchUser(OAuthAuthorization.Web("auth-code", REDIRECT_URI)) }

        assertEquals(AuthError.AUTH_OAUTH_RATE_LIMITED, error.errorCode)
        assertEquals(
            "카카오 호출 한도를 넘었다: step=사용자 조회, status=429, vendorType=null, vendorCode=null",
            error.detail,
        )
        assertFalse("kakao-access-marker" in output.out, "받은 카카오 토큰이 로그에 남았다")
        assertFalse("API limit has been exceeded" in output.out, "응답 본문이 로그에 남았다")
    }

    @Test
    fun `토큰 발급 중 카카오 서버 오류는 연동 실패로 바꾼다`() {
        server.enqueue(json(503, """{"error":"server_error"}"""))

        val error =
            assertFailsWith<AppException> { client.fetchUser(OAuthAuthorization.Web("auth-code", REDIRECT_URI)) }

        assertEquals(AuthError.AUTH_OAUTH_UNAVAILABLE, error.errorCode)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `토큰 발급이 401 이면 앱 정보 문제라 인가 코드 탓으로 돌리지 않고 연동 실패로 바꾼다`() {
        server.enqueue(
            json(
                401,
                """{"error":"invalid_client","error_description":"Bad client credentials","error_code":"KOE010"}""",
            ),
        )

        val error =
            assertFailsWith<AppException> { client.fetchUser(OAuthAuthorization.Web("auth-code", REDIRECT_URI)) }

        assertEquals(AuthError.AUTH_OAUTH_UNAVAILABLE, error.errorCode)
        assertEquals(
            "카카오 호출이 실패했다: step=토큰 발급, status=401, vendorType=invalid_client, vendorCode=KOE010",
            error.detail,
        )
    }

    @Test
    fun `카카오 실패는 로그로 남기지 않고 예외 상세에만 담는다`(output: CapturedOutput) {
        server.enqueue(json(400, """{"error":"invalid_grant","error_code":"KOE320"}"""))
        server.enqueue(json(401, """{"error":"invalid_client","error_code":"KOE010"}"""))
        server.enqueue(json(429, """{"error":"rate_limit_exceeded","error_code":"KOE009"}"""))
        server.enqueue(json(500, """{"error":"server_error"}"""))

        repeat(4) {
            assertFailsWith<AppException> { client.fetchUser(OAuthAuthorization.Web("auth-code", REDIRECT_URI)) }
        }
        assertFailsWith<AppException> {
            client.fetchUser(OAuthAuthorization.Web("auth-code", "https://evil.example.com/callback"))
        }

        val clientLines = output.out.lines().filter { "KakaoOAuthClient" in it || "카카오" in it }
        assertTrue(clientLines.isEmpty(), "받는 쪽(GlobalExceptionHandler)이 한 줄로 남겨야 한다: $clientLines")
    }

    @Test
    fun `응답 시간을 넘긴 실패는 상세에 단계와 원인 종류를 담는다`() {
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .headersDelay(2, TimeUnit.SECONDS)
                .body("""{"access_token":"kakao-access"}""")
                .build(),
        )
        val impatientClient = clientWithReadTimeout(Duration.ofMillis(300))

        val error =
            assertFailsWith<AppException> {
                impatientClient.fetchUser(OAuthAuthorization.Web("auth-code", REDIRECT_URI))
            }

        assertEquals("카카오 호출이 실패했다: step=토큰 발급, cause=ResourceAccessException", error.detail)
    }

    @Test
    fun `토큰 발급 응답에 토큰이 없으면 연동 실패로 바꾸고 상세에 단계와 상태를 담는다`() {
        server.enqueue(json(200, "{}"))

        val error =
            assertFailsWith<AppException> { client.fetchUser(OAuthAuthorization.Web("auth-code", REDIRECT_URI)) }

        assertEquals(AuthError.AUTH_OAUTH_UNAVAILABLE, error.errorCode)
        assertEquals("카카오 응답에 값이 없다: step=토큰 발급, status=200", error.detail)
    }

    @Test
    fun `사용자 조회 응답 본문이 비면 연동 실패로 바꾸고 상세에 단계와 상태를 담는다`() {
        server.enqueue(json(200, """{"access_token":"kakao-access"}"""))
        server.enqueue(MockResponse.Builder().code(204).build())

        val error =
            assertFailsWith<AppException> { client.fetchUser(OAuthAuthorization.Web("auth-code", REDIRECT_URI)) }

        assertEquals(AuthError.AUTH_OAUTH_UNAVAILABLE, error.errorCode)
        assertEquals("카카오 응답에 값이 없다: step=사용자 조회, status=204", error.detail)
    }

    @Test
    fun `토큰 발급 오류 본문이 JSON 이 아니어도 상태 코드로 판단한다`() {
        server.enqueue(json(400, "not json"))

        val error =
            assertFailsWith<AppException> { client.fetchUser(OAuthAuthorization.Web("auth-code", REDIRECT_URI)) }

        assertEquals(AuthError.AUTH_INVALID_OAUTH_CODE, error.errorCode)
    }

    @Test
    fun `로그인 실패 로그와 예외에 인가 코드 · 앱 시크릿 · 카카오 토큰 · 오류 설명을 남기지 않는다`(output: CapturedOutput) {
        val code = "auth-code-marker"
        for (status in listOf(400, 401, 429, 500)) {
            server.enqueue(
                json(
                    status,
                    """{"error":"has space marker","error_description":"description-marker","error_code":"KOE320"}""",
                ),
            )
            assertFailsWith<AppException> {
                client.fetchUser(OAuthAuthorization.Web(code, REDIRECT_URI))
            }.also(::assertNoSecretIn)
        }
        // 토큰은 받았는데 사용자 조회가 실패한 경우: 받은 카카오 토큰이 남지 않아야 한다.
        server.enqueue(json(200, """{"access_token":"kakao-access-marker"}"""))
        server.enqueue(json(401, """{"msg":"description-marker","code":-401}"""))
        assertFailsWith<AppException> {
            client.fetchUser(OAuthAuthorization.Web(code, REDIRECT_URI))
        }.also(::assertNoSecretIn)

        for (secret in listOf(
            code,
            "test-client-secret",
            "kakao-access-marker",
            "description-marker",
            "has space marker",
        )) {
            assertFalse(secret in output.out, "로그에 남았다: $secret")
        }
    }

    private fun assertNoSecretIn(error: AppException) {
        val messages = generateSequence<Throwable>(error) { it.cause }.mapNotNull { it.message }.toList()
        for (secret in listOf("auth-code-marker", "test-client-secret", "kakao-access-marker", "description-marker")) {
            assertTrue(messages.none { secret in it }, "예외 메시지에 남았다: $secret $messages")
        }
    }

    @Test
    fun `카카오 서버 오류는 연동 실패로 바꾼다`() {
        server.enqueue(json(200, """{"access_token":"kakao-access","token_type":"bearer","expires_in":21599}"""))
        server.enqueue(json(500, """{"msg":"internal error","code":-1}"""))

        val error =
            assertFailsWith<AppException> { client.fetchUser(OAuthAuthorization.Web("auth-code", REDIRECT_URI)) }

        assertEquals(AuthError.AUTH_OAUTH_UNAVAILABLE, error.errorCode)
    }

    @Test
    fun `카카오 오류 응답 본문은 예외와 그 원인에 남기지 않는다`() {
        server.enqueue(json(200, """{"access_token":"kakao-access","token_type":"bearer","expires_in":21599}"""))
        server.enqueue(json(500, """{"msg":"kakao-body-marker","code":-1}"""))

        val error =
            assertFailsWith<AppException> { client.fetchUser(OAuthAuthorization.Web("auth-code", REDIRECT_URI)) }

        assertEquals(AuthError.AUTH_OAUTH_UNAVAILABLE, error.errorCode)
        val messages = generateSequence<Throwable>(error) { it.cause }.mapNotNull { it.message }.toList()
        assertTrue(messages.none { "kakao-body-marker" in it }, "예외 메시지에 응답 본문이 남았다: $messages")
    }

    @Test
    fun `응답 시간을 넘기면 연동 실패로 바꾼다`() {
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .headersDelay(2, TimeUnit.SECONDS)
                .body("""{"access_token":"kakao-access"}""")
                .build(),
        )
        val impatientClient = clientWithReadTimeout(Duration.ofMillis(300))

        val error =
            assertFailsWith<AppException> {
                impatientClient.fetchUser(OAuthAuthorization.Web("auth-code", REDIRECT_URI))
            }

        assertEquals(AuthError.AUTH_OAUTH_UNAVAILABLE, error.errorCode)
    }

    @Test
    fun `앱 정보가 없으면 카카오를 부르지 않고 연동 실패로 끝낸다`() {
        val unconfigured = KakaoOAuthClient(
            KakaoProperties(
                clientId = "",
                clientSecret = "",
                allowedRedirectUris = emptyList(),
                authBaseUrl = server.url("/").toString().removeSuffix("/"),
            ),
        )

        val error =
            assertFailsWith<AppException> { unconfigured.fetchUser(OAuthAuthorization.Web("auth-code", REDIRECT_URI)) }

        assertEquals(AuthError.AUTH_OAUTH_UNAVAILABLE, error.errorCode)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `허용 목록에 있는 다른 리다이렉트 URI 로 받으면 그 주소로 교환한다`() {
        server.enqueue(json(200, """{"access_token":"kakao-access"}"""))
        server.enqueue(json(200, """{"id":1}"""))

        client.fetchUser(OAuthAuthorization.Web("auth-code", LOCAL_REDIRECT_URI))

        assertEquals(LOCAL_REDIRECT_URI, formOf(server.takeRequest().body!!.utf8())["redirect_uri"])
    }

    @Test
    fun `허용 목록에 없는 리다이렉트 URI 면 카카오를 부르지 않고 거절한다`() {
        val notAllowed = listOf(
            "https://evil.example.com/auth/kakao/callback",
            "$REDIRECT_URI/extra",
            "$REDIRECT_URI?next=/",
            REDIRECT_URI.uppercase(),
            " $REDIRECT_URI",
            "",
        )

        for (redirectUri in notAllowed) {
            val error =
                assertFailsWith<AppException>(redirectUri) {
                    client.fetchUser(OAuthAuthorization.Web("auth-code", redirectUri))
                }

            assertEquals(AuthError.AUTH_REDIRECT_URI_NOT_ALLOWED, error.errorCode, redirectUri)
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `어드민 키로 카카오 회원번호의 연결을 끊는다`() {
        server.enqueue(json(200, """{"id":4012345678}"""))

        client.unlink(kakaoCredential("4012345678"))

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/v1/user/unlink", request.url.encodedPath)
        assertEquals("KakaoAK $ADMIN_KEY", request.headers["Authorization"])
        assertEquals(
            mapOf("target_id_type" to "user_id", "target_id" to "4012345678"),
            formOf(request.body!!.utf8()),
        )
    }

    @Test
    fun `앱과 연결되지 않은 계정(-101)이면 이미 끊긴 것으로 보고 성공한다`() {
        server.enqueue(json(400, """{"msg":"user not linked","code":-101}"""))

        client.unlink(kakaoCredential("4012345678"))

        assertEquals(1, server.requestCount)
    }

    @Test
    fun `연결 끊기를 카카오가 다른 이유로 거절하면 연동 실패로 바꾼다`() {
        server.enqueue(json(401, """{"msg":"this access token does not exist","code":-401}"""))

        val error = assertFailsWith<AppException> { client.unlink(kakaoCredential("4012345678")) }

        assertEquals(AuthError.AUTH_OAUTH_UNAVAILABLE, error.errorCode)
    }

    @Test
    fun `연결 끊기 호출 한도를 넘으면 다른 실패와 구분해 호출 한도 초과로 바꾼다`() {
        server.enqueue(json(429, """{"msg":"rate limit","code":-10}"""))

        val error = assertFailsWith<AppException> { client.unlink(kakaoCredential("4012345678")) }

        assertEquals(AuthError.AUTH_OAUTH_RATE_LIMITED, error.errorCode)
    }

    @Test
    fun `연결 끊기 중 카카오 서버 오류는 연동 실패로 바꾼다`() {
        server.enqueue(json(500, """{"msg":"internal","code":-1}"""))

        val error = assertFailsWith<AppException> { client.unlink(kakaoCredential("4012345678")) }

        assertEquals(AuthError.AUTH_OAUTH_UNAVAILABLE, error.errorCode)
    }

    @Test
    fun `연결 끊기 응답 시간을 넘기면 연동 실패로 바꾼다`() {
        val slowClient = clientWithReadTimeout(Duration.ofMillis(200))
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .addHeader("Content-Type", "application/json")
                .body("""{"id":1}""")
                .headersDelay(1, TimeUnit.SECONDS)
                .build(),
        )

        val error = assertFailsWith<AppException> { slowClient.unlink(kakaoCredential("1")) }

        assertEquals(AuthError.AUTH_OAUTH_UNAVAILABLE, error.errorCode)
    }

    @Test
    fun `어드민 키가 없으면 카카오를 부르지 않고 연결 끊기를 건너뛴다`() {
        val noKeyClient = clientWithReadTimeout(Duration.ofSeconds(5), adminKey = "")

        noKeyClient.unlink(kakaoCredential("4012345678"))

        assertEquals(0, server.requestCount)
    }

    private fun json(code: Int, body: String): MockResponse = MockResponse.Builder()
        .code(code)
        .addHeader("Content-Type", "application/json;charset=UTF-8")
        .body(body)
        .build()

    private fun kakaoCredential(userId: String) =
        MemberCredential.create(memberId = 1, AuthProvider.KAKAO, userId, Instant.parse("2026-12-23T03:00:00Z"))

    companion object {
        private const val ADMIN_KEY = "test-admin-key"
        private const val REDIRECT_URI = "https://web.example.com/auth/kakao/callback"
        private const val LOCAL_REDIRECT_URI = "http://localhost:3000/auth/kakao/callback"
    }

    private fun formOf(body: String): Map<String, String> = body.split("&").associate {
        val (key, value) = it.split("=", limit = 2)
        java.net.URLDecoder.decode(key, Charsets.UTF_8) to java.net.URLDecoder.decode(value, Charsets.UTF_8)
    }
}
