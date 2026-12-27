package com.depromeet.checkout.infra.external.apple

import com.depromeet.checkout.core.auth.AppleNotification
import com.depromeet.checkout.core.auth.AppleNotificationType
import com.depromeet.checkout.core.auth.OAuthAuthorization
import com.depromeet.checkout.core.auth.OAuthUser
import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.member.AuthError
import com.depromeet.checkout.core.member.AuthProvider
import com.depromeet.checkout.core.member.MemberCredential
import com.depromeet.checkout.core.member.OAuthToken
import com.depromeet.checkout.infra.security.crypto.CredentialCipher
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.crypto.ECDSAVerifier
import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.PlainJWT
import com.nimbusds.jwt.SignedJWT
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import java.net.URLDecoder
import java.security.interfaces.ECPublicKey
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.Date
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@ExtendWith(OutputCaptureExtension::class)
class AppleOAuthClientTest {
    private val server = MockWebServer()
    private val cipher = CredentialCipher.fromBase64(AppleTestKeys.cipherKeyBase64)
    private val requests = CopyOnWriteArrayList<Pair<String, String>>()
    private var keysResponse: () -> MockResponse = { json(200, AppleTestKeys.jwks(AppleTestKeys.appleKey)) }
    private var tokenResponse: () -> MockResponse = { tokens(AppleTestKeys.sign(claims())) }
    private var revokeResponse: () -> MockResponse = { MockResponse.Builder().code(200).build() }
    private lateinit var client: AppleOAuthClient

    @BeforeEach
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.url.encodedPath
                requests += path to (request.body?.utf8() ?: "")
                return when (path) {
                    "/auth/keys" -> keysResponse()
                    "/auth/token" -> tokenResponse()
                    "/auth/revoke" -> revokeResponse()
                    else -> MockResponse.Builder().code(404).build()
                }
            }
        }
        server.start()
        client = client()
    }

    @AfterEach
    fun tearDown() {
        server.close()
    }

    @Test
    fun `코드를 교환해 받은 신원 토큰으로 사용자와 암호화한 토큰을 준다`() {
        val result = client.fetchUser(login(name = "홍길동"))

        assertEquals(
            OAuthUser(AuthProvider.APPLE, USER_ID, "홍길동", "relay@privaterelay.appleid.com"),
            result.copy(oauthToken = null),
        )
        assertEquals(CLIENT_ID, result.oauthToken!!.clientId)
        assertEquals("apple-refresh-marker", cipher.decrypt(result.oauthToken!!.encryptedRefreshToken))
    }

    @Test
    fun `신원 토큰에 이메일이 없으면 비워 둔다`() {
        tokenResponse = { tokens(AppleTestKeys.sign(claims { claim("email", null) })) }

        val result = client.fetchUser(login())

        assertNull(result.email)
        assertNull(result.nickname)
    }

    @Test
    fun `코드 교환에 앱 정보와 ES256 클라이언트 시크릿과 콜백 주소를 싣는다`() {
        client.fetchUser(login())

        val form = formOf(requests.single { it.first == "/auth/token" }.second)
        assertEquals(setOf("grant_type", "code", "redirect_uri", "client_id", "client_secret"), form.keys)
        assertEquals("authorization_code", form["grant_type"])
        assertEquals("auth-code-marker", form["code"])
        assertEquals(REDIRECT_URI, form["redirect_uri"])
        assertEquals(CLIENT_ID, form["client_id"])
        assertClientSecret(form.getValue("client_secret"), CLIENT_ID)
    }

    @Test
    fun `허용 목록에 글자 그대로 없는 콜백 주소면 애플을 부르지 않고 거절한다`() {
        val uris = listOf("$REDIRECT_URI/", "$REDIRECT_URI?x=1", "https://evil.example.com/auth/apple/callback", "")

        for (uri in uris) {
            val error = assertFailsWith<AppException>(uri) { client.fetchUser(login(redirectUri = uri)) }
            assertEquals(AuthError.AUTH_REDIRECT_URI_NOT_ALLOWED, error.errorCode)
            assertEquals("애플 리다이렉트 URI 가 허용 목록에 없다", error.detail)
        }
        assertTrue(requests.isEmpty())
    }

    @Test
    fun `교환해 받은 신원 토큰의 값이 하나라도 어긋나면 거절한다`() {
        val wrong = mapOf(
            "iss" to claims { issuer("https://evil.example.com") },
            "aud" to claims { audience("other.app") },
            "aud 가 App ID" to claims { audience(APP_ID) },
            "exp" to claims { expirationTime(Date.from(NOW)) },
            "exp 없음" to claims { expirationTime(null) },
            "sub 없음" to claims { subject(null) },
        )

        for ((name, claims) in wrong) {
            tokenResponse = { tokens(AppleTestKeys.sign(claims)) }
            val error = assertFailsWith<AppException>(name) { client.fetchUser(login()) }
            assertEquals(AuthError.AUTH_INVALID_OAUTH_CODE, error.errorCode, name)
        }
    }

    @Test
    fun `애플 키로 서명하지 않았거나 형식이 틀린 신원 토큰은 거절한다`() {
        val tokens = listOf(
            AppleTestKeys.sign(claims(), AppleTestKeys.otherKey),
            PlainJWT(claims()).serialize(),
            "not-a-jwt",
        )

        for (token in tokens) {
            tokenResponse = { tokens(token) }
            val error = assertFailsWith<AppException> { client.fetchUser(login()) }
            assertEquals(AuthError.AUTH_INVALID_OAUTH_CODE, error.errorCode)
        }
    }

    @Test
    fun `공개 키는 캐시하고 모르는 키로 서명된 토큰이 오면 다시 받는다`() {
        repeat(3) { client.fetchUser(login()) }
        assertEquals(1, keyRequests())

        keysResponse = { json(200, AppleTestKeys.jwks(AppleTestKeys.appleKey, AppleTestKeys.rotatedKey)) }
        tokenResponse = { tokens(AppleTestKeys.sign(claims(), AppleTestKeys.rotatedKey)) }
        client.fetchUser(login())

        assertEquals(2, keyRequests())
    }

    @Test
    fun `모르는 키로 서명된 알림이 쏟아져도 공개 키를 계속 받지 않고 잘못된 토큰으로 거절한다`() {
        client.fetchUser(login())
        val unknown = AppleTestKeys.sign(claims(), RSAKey.Builder(AppleTestKeys.otherKey).keyID("unknown").build())

        repeat(10) {
            val error = assertFailsWith<AppException> { client.readNotification(unknown) }
            assertEquals(AuthError.AUTH_INVALID_OAUTH_CODE, error.errorCode)
        }

        assertTrue(keyRequests() <= 3, "공개 키를 너무 자주 받았다: ${keyRequests()}")
        client.fetchUser(login())
    }

    @Test
    fun `공개 키를 받지 못하면 토큰 탓으로 돌리지 않고 연동 실패로 바꾼다`() {
        keysResponse = { MockResponse.Builder().code(500).build() }

        val error = assertFailsWith<AppException> { client.fetchUser(login()) }

        assertEquals(AuthError.AUTH_OAUTH_UNAVAILABLE, error.errorCode)
        assertTrue("step=공개 키 조회" in error.detail.toString(), error.detail)
    }

    @Test
    fun `공개 키를 받다가 애플의 호출 한도를 넘으면 조회 횟수 제한에 걸린 뒤에도 호출 한도 초과로 바꾼다`() {
        keysResponse = { MockResponse.Builder().code(429).build() }

        repeat(5) {
            val error = assertFailsWith<AppException> { client.fetchUser(login()) }

            assertEquals(AuthError.AUTH_OAUTH_RATE_LIMITED, error.errorCode, "${it + 1}번째")
            assertTrue("애플 호출 한도를 넘었다: step=공개 키 조회, status=429" in error.detail.toString(), error.detail)
        }
        assertTrue(keyRequests() <= 2, "공개 키를 너무 자주 받았다: ${keyRequests()}")
    }

    @Test
    fun `공개 키를 계속 받지 못해 조회 횟수 제한에 걸려도 정상 토큰을 잘못됐다고 하지 않는다`() {
        val broken = listOf(MockResponse.Builder().code(500).build(), json(200, "not json"))
        for (response in broken) {
            keysResponse = { response }
            val client = client()

            repeat(5) {
                val error = assertFailsWith<AppException> { client.fetchUser(login()) }

                assertEquals(AuthError.AUTH_OAUTH_UNAVAILABLE, error.errorCode, "${it + 1}번째")
                assertTrue("step=공개 키 조회" in error.detail.toString(), error.detail)
            }
        }
    }

    @Test
    fun `애플이 인가 코드를 거절하면 잘못된 인가 코드로 실패한다`() {
        tokenResponse = { json(400, """{"error":"invalid_grant","error_description":"description-marker"}""") }

        val error = assertFailsWith<AppException> { client.fetchUser(login()) }

        assertEquals(AuthError.AUTH_INVALID_OAUTH_CODE, error.errorCode)
        assertEquals("애플이 인가 코드를 거절했다: step=토큰 발급, status=400, vendorType=invalid_grant", error.detail)
    }

    @Test
    fun `앱 정보 오류와 애플 장애는 인가 코드 탓으로 돌리지 않고 연동 실패로 바꾼다`() {
        val responses = listOf(
            json(400, """{"error":"invalid_client"}"""),
            json(401, """{"error":"invalid_client"}"""),
            json(400, "not json"),
            json(500, "{}"),
        )

        for (response in responses) {
            tokenResponse = { response }
            val error = assertFailsWith<AppException> { client.fetchUser(login()) }
            assertEquals(AuthError.AUTH_OAUTH_UNAVAILABLE, error.errorCode)
            assertTrue(error.detail.toString().startsWith("애플 호출이 실패했다: step=토큰 발급, status="), error.detail)
        }
    }

    @Test
    fun `호출 한도를 넘으면 호출 한도 초과로 바꾼다`() {
        tokenResponse = { json(429, "{}") }

        val error = assertFailsWith<AppException> { client.fetchUser(login()) }

        assertEquals(AuthError.AUTH_OAUTH_RATE_LIMITED, error.errorCode)
        assertEquals("애플 호출 한도를 넘었다: step=토큰 발급, status=429, vendorType=null", error.detail)
    }

    @Test
    fun `응답 시간을 넘기면 연동 실패로 바꾼다`() {
        client.fetchUser(login())
        tokenResponse = {
            MockResponse.Builder().code(200).headersDelay(2, TimeUnit.SECONDS).body("{}").build()
        }
        val impatient = client(readTimeout = Duration.ofMillis(300))

        val error = assertFailsWith<AppException> { impatient.fetchUser(login()) }

        assertEquals("애플 호출이 실패했다: step=토큰 발급, cause=ResourceAccessException", error.detail)
    }

    @Test
    fun `교환 결과에 리프레시 토큰이나 신원 토큰이 없으면 연동 실패로 바꾼다`() {
        val bodies = listOf("{}", """{"refresh_token":"r"}""", """{"id_token":"${AppleTestKeys.sign(claims())}"}""")

        for (body in bodies) {
            tokenResponse = { json(200, body) }
            val error = assertFailsWith<AppException> { client.fetchUser(login()) }
            assertEquals(AuthError.AUTH_OAUTH_UNAVAILABLE, error.errorCode)
            assertEquals("애플 응답에 값이 없다: step=토큰 발급, status=200", error.detail)
        }
    }

    @Test
    fun `저장한 토큰을 풀어 로그인한 client_id 로 연결을 끊는다`() {
        client.unlink(credential(OAuthToken(cipher.encrypt("stored-refresh"), "login.client.id")))

        val form = formOf(requests.single().second)
        assertEquals("/auth/revoke", requests.single().first)
        assertEquals("stored-refresh", form["token"])
        assertEquals("refresh_token", form["token_type_hint"])
        assertEquals("login.client.id", form["client_id"])
        assertClientSecret(form.getValue("client_secret"), "login.client.id")
    }

    @Test
    fun `연결 끊기가 실패하면 실패로 끝낸다`() {
        val credential = credential(OAuthToken(cipher.encrypt("stored-refresh"), CLIENT_ID))
        val expected = mapOf(
            400 to AuthError.AUTH_OAUTH_UNAVAILABLE,
            429 to AuthError.AUTH_OAUTH_RATE_LIMITED,
            500 to AuthError.AUTH_OAUTH_UNAVAILABLE,
        )

        for ((status, code) in expected) {
            revokeResponse = { json(status, """{"error":"invalid_client"}""") }
            val error = assertFailsWith<AppException> { client.unlink(credential) }
            assertEquals(code, error.errorCode)
            assertTrue("step=연결 끊기" in error.detail.toString(), error.detail)
        }
    }

    @Test
    fun `저장한 토큰을 풀 수 없으면 애플을 부르지 않고 실패한다`() {
        val error = assertFailsWith<AppException> { client.unlink(credential(OAuthToken("broken", CLIENT_ID))) }

        assertEquals(AuthError.AUTH_OAUTH_UNAVAILABLE, error.errorCode)
        assertTrue(requests.isEmpty())
    }

    @Test
    fun `앱 정보가 없으면 애플을 부르지 않고 연동 실패로 끝낸다`() {
        val unconfigured = AppleOAuthClient(AppleProperties(baseUrl = baseUrl()), null, null, CLOCK)
        val credential = credential(OAuthToken("encrypted", CLIENT_ID))

        for (call in listOf<() -> Unit>(
            { unconfigured.fetchUser(login()) },
            { unconfigured.unlink(credential) },
            { unconfigured.readNotification("payload") },
        )) {
            assertEquals(AuthError.AUTH_OAUTH_UNAVAILABLE, assertFailsWith<AppException> { call() }.errorCode)
        }
        assertTrue(requests.isEmpty())
    }

    @Test
    fun `서명된 알림에서 종류와 사용자를 읽는다`() {
        val expected = mapOf(
            "consent-revoked" to AppleNotificationType.CONSENT_REVOKED,
            "account-deleted" to AppleNotificationType.ACCOUNT_DELETED,
            "email-disabled" to AppleNotificationType.EMAIL_CHANGED,
            "email-enabled" to AppleNotificationType.EMAIL_CHANGED,
            "brand-new-event" to AppleNotificationType.UNKNOWN,
        )

        for ((name, type) in expected) {
            val payload = AppleTestKeys.sign(notification(mapOf("type" to name, "sub" to USER_ID)))
            assertEquals(AppleNotification(type, USER_ID), client.readNotification(payload), name)
        }
    }

    @Test
    fun `알림의 events 가 JSON 문자열이어도 읽는다`() {
        val payload = AppleTestKeys.sign(notification("""{"type":"consent-revoked","sub":"$USER_ID"}"""))

        assertEquals(
            AppleNotification(AppleNotificationType.CONSENT_REVOKED, USER_ID),
            client.readNotification(payload),
        )
    }

    @Test
    fun `알림에서 일이 생긴 시각을 읽고 없거나 숫자가 아니면 비운다`() {
        val expected = mapOf(
            // 12/26 개발 서버에서 받은 실제 알림의 모양(JSON 문자열, 밀리초).
            """{"type":"consent-revoked","sub":"$USER_ID","event_time":1798273066247}""" to
                Instant.parse("2026-12-26T08:17:46.247Z"),
            // 애플 문서의 예시 모양(초).
            """{"type":"consent-revoked","sub":"$USER_ID","event_time":1508184845}""" to
                Instant.parse("2017-10-16T20:14:05Z"),
            """{"type":"consent-revoked","sub":"$USER_ID"}""" to null,
            """{"type":"consent-revoked","sub":"$USER_ID","event_time":"soon"}""" to null,
            """{"type":"consent-revoked","sub":"$USER_ID","event_time":0}""" to null,
        )

        for ((events, occurredAt) in expected) {
            val payload = AppleTestKeys.sign(notification(events))
            assertEquals(occurredAt, client.readNotification(payload).occurredAt, events)
        }
    }

    @Test
    fun `서명 · 발급자 · 받는 앱이 다르거나 사용자가 없는 알림은 거절한다`() {
        val events = mapOf("type" to "consent-revoked", "sub" to USER_ID)
        val payloads = listOf(
            AppleTestKeys.sign(notification(events), AppleTestKeys.otherKey),
            AppleTestKeys.sign(notification(events) { issuer("https://evil.example.com") }),
            AppleTestKeys.sign(notification(events) { audience("other.app") }),
            AppleTestKeys.sign(notification(events) { audience(CLIENT_ID) }),
            AppleTestKeys.sign(notification(mapOf("type" to "consent-revoked"))),
            AppleTestKeys.sign(notification(null)),
            "not-a-jwt",
        )

        for (payload in payloads) {
            val error = assertFailsWith<AppException> { client.readNotification(payload) }
            assertEquals(AuthError.AUTH_INVALID_OAUTH_CODE, error.errorCode)
        }
    }

    @Test
    fun `실패해도 로그와 예외에 코드 · 토큰 · 이메일 · 오류 설명을 남기지 않는다`(output: CapturedOutput) {
        val identityToken = AppleTestKeys.sign(claims { audience("other.app") })
        val errors = mutableListOf<AppException>()
        for (status in listOf(400, 429, 500)) {
            tokenResponse =
                { json(status, """{"error":"has space marker","error_description":"description-marker"}""") }
            errors += assertFailsWith<AppException> { client.fetchUser(login()) }
        }
        tokenResponse = { tokens(identityToken) }
        errors += assertFailsWith<AppException> { client.fetchUser(login()) }
        tokenResponse = { tokens("$identityToken-broken") }
        errors += assertFailsWith<AppException> { client.fetchUser(login()) }
        errors += assertFailsWith<AppException> { client.fetchUser(login(redirectUri = "https://uri-marker")) }
        errors += assertFailsWith<AppException> { client.readNotification("payload-marker") }

        val messages = errors.flatMap { e -> generateSequence<Throwable>(e) { it.cause }.mapNotNull { it.message } }
        val secrets = listOf(
            "auth-code-marker", "apple-refresh-marker", "description-marker", "has space marker",
            "relay@privaterelay.appleid.com", "payload-marker", "uri-marker", USER_ID, identityToken,
            AppleTestKeys.privateKeyBase64,
        )
        for (secret in secrets) {
            assertFalse(secret in output.out, "로그에 남았다: $secret")
            assertTrue(messages.none { secret in it }, "예외 메시지에 남았다: $secret")
        }
    }

    private fun client(readTimeout: Duration = Duration.ofSeconds(5)): AppleOAuthClient {
        val properties = AppleProperties(
            teamId = "TEAMID1234",
            keyId = "KEYID12345",
            privateKey = AppleTestKeys.privateKeyBase64,
            webClientId = CLIENT_ID,
            appId = APP_ID,
            allowedRedirectUris = listOf(REDIRECT_URI),
            baseUrl = baseUrl(),
            connectTimeout = Duration.ofMillis(500),
            readTimeout = readTimeout,
        )
        return AppleOAuthClient(properties, AppleSigningKey.fromBase64(properties.privateKey), cipher, CLOCK)
    }

    private fun baseUrl() = server.url("/").toString().removeSuffix("/")

    private fun keyRequests() = requests.count { it.first == "/auth/keys" }

    private fun login(redirectUri: String = REDIRECT_URI, name: String? = null) =
        OAuthAuthorization.Web("auth-code-marker", redirectUri, name)

    private fun claims(change: JWTClaimsSet.Builder.() -> Unit = {}): JWTClaimsSet = JWTClaimsSet.Builder()
        .issuer("https://appleid.apple.com")
        .audience(CLIENT_ID)
        .subject(USER_ID)
        .expirationTime(Date.from(NOW.plusSeconds(600)))
        .claim("email", "relay@privaterelay.appleid.com")
        .apply(change)
        .build()

    /** 애플 알림에는 만료 시각이 없다. */
    private fun notification(events: Any?, change: JWTClaimsSet.Builder.() -> Unit = {}): JWTClaimsSet =
        JWTClaimsSet.Builder()
            .issuer("https://appleid.apple.com")
            .audience(APP_ID)
            .issueTime(Date.from(NOW))
            .claim("events", events)
            .apply(change)
            .build()

    private fun assertClientSecret(secret: String, clientId: String) {
        val jwt = SignedJWT.parse(secret)
        assertTrue(jwt.verify(ECDSAVerifier(AppleTestKeys.clientKeyPair.public as ECPublicKey)))
        assertEquals(JWSAlgorithm.ES256, jwt.header.algorithm)
        assertEquals("KEYID12345", jwt.header.keyID)
        assertEquals("TEAMID1234", jwt.jwtClaimsSet.issuer)
        assertEquals(clientId, jwt.jwtClaimsSet.subject)
        assertEquals(listOf("https://appleid.apple.com"), jwt.jwtClaimsSet.audience)
        assertEquals(NOW, jwt.jwtClaimsSet.issueTime.toInstant())
        assertTrue(jwt.jwtClaimsSet.expirationTime.toInstant().isAfter(NOW))
    }

    private fun credential(token: OAuthToken) =
        MemberCredential.create(1, AuthProvider.APPLE, USER_ID, NOW).copy(oauthToken = token)

    private fun tokens(idToken: String) =
        json(200, """{"access_token":"a","refresh_token":"apple-refresh-marker","id_token":"$idToken"}""")

    private fun json(code: Int, body: String): MockResponse = MockResponse.Builder()
        .code(code)
        .addHeader("Content-Type", "application/json;charset=UTF-8")
        .body(body)
        .build()

    private fun formOf(body: String): Map<String, String> = body.split("&").associate {
        val (key, value) = it.split("=", limit = 2)
        URLDecoder.decode(key, Charsets.UTF_8) to URLDecoder.decode(value, Charsets.UTF_8)
    }

    companion object {
        private const val CLIENT_ID = "com.example.web"
        private const val APP_ID = "com.example.app"
        private const val REDIRECT_URI = "https://web.example.com/auth/apple/callback"
        private const val USER_ID = "001234.apple-user.0001"
        private val NOW = Instant.parse("2026-12-22T03:00:00Z")
        private val CLOCK = Clock.fixed(NOW, ZoneOffset.UTC)
    }
}
