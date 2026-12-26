package com.depromeet.checkout.infra.external.apple

import com.depromeet.checkout.core.auth.AppleLoginClient
import com.depromeet.checkout.core.auth.AppleNotification
import com.depromeet.checkout.core.auth.AppleNotificationType
import com.depromeet.checkout.core.auth.OAuthAuthorization
import com.depromeet.checkout.core.auth.OAuthUser
import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.common.error.causeName
import com.depromeet.checkout.core.member.AuthError
import com.depromeet.checkout.core.member.AuthProvider
import com.depromeet.checkout.core.member.MemberCredential
import com.depromeet.checkout.core.member.OAuthToken
import com.depromeet.checkout.infra.external.ExternalErrors
import com.depromeet.checkout.infra.security.crypto.CredentialCipher
import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty
import org.springframework.http.MediaType
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.util.LinkedMultiValueMap
import org.springframework.web.client.RestClient
import tools.jackson.databind.json.JsonMapper
import java.net.http.HttpClient
import java.time.Clock
import java.time.Instant

/**
 * 애플 로그인(웹). 애플에는 사용자 정보 조회 API 가 없어, 인가 코드를 교환해 받은 신원 토큰을 검증해 사용자를 알아낸다.
 * 함께 받은 애플 리프레시 토큰은 탈퇴할 때 연결을 끊는 데만 쓰고, 암호화한 값만 내보낸다.
 * [signingKey] 나 [cipher] 가 없으면(설정 안 됨) 애플을 부르지 않고 모든 호출을 실패시킨다.
 * 실패는 로그로 남기지 않고 사유를 [AppException.detail] 에 담는다. 받는 쪽(API 의 GlobalExceptionHandler)이 한 줄로 남긴다.
 */
class AppleOAuthClient(
    private val properties: AppleProperties,
    private val signingKey: AppleSigningKey?,
    private val cipher: CredentialCipher?,
    private val clock: Clock,
) : AppleLoginClient {
    override val provider = AuthProvider.APPLE

    private val verifier = AppleTokenVerifier(properties, clock, ::fetchKeys)

    private val restClient: RestClient = RestClient.builder()
        .requestFactory(
            JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(properties.connectTimeout).build(),
            ).apply { setReadTimeout(properties.readTimeout) },
        )
        .build()

    override fun fetchUser(authorization: OAuthAuthorization): OAuthUser = when (authorization) {
        is OAuthAuthorization.Web -> fetchWebUser(authorization)
    }

    private fun fetchWebUser(authorization: OAuthAuthorization.Web): OAuthUser {
        requireConfigured()
        if (!properties.isAllowedRedirectUri(authorization.redirectUri)) {
            // 요청 값은 상세에 넣지 않는다. 사용자가 보낸 값이라 로그에 무엇이 들어올지 모른다.
            throw AppException(AuthError.AUTH_REDIRECT_URI_NOT_ALLOWED, "애플 리다이렉트 URI 가 허용 목록에 없다")
        }
        val clientId = properties.webClientId
        val tokens = exchange(authorization, clientId)
        val identity = verifier.verifyIdentityToken(tokens.idToken)

        return OAuthUser(
            provider = AuthProvider.APPLE,
            providerUserId = identity.subject,
            nickname = authorization.name,
            email = identity.getClaim("email") as? String,
            oauthToken = OAuthToken(cipher!!.encrypt(tokens.refreshToken), clientId),
        )
    }

    /**
     * 저장해 둔 애플 토큰을 취소한다(`POST /auth/revoke`). 토큰을 받은 client_id 로 불러야 한다.
     * 이미 취소된 토큰이어도 애플이 200 으로 답하므로 따로 가르지 않는다.
     */
    override fun unlink(credential: MemberCredential) {
        requireConfigured()
        val token = checkNotNull(credential.oauthToken) { "애플 로그인 수단에 토큰이 없다 memberId=${credential.memberId}" }
        val refreshToken = try {
            cipher!!.decrypt(token.encryptedRefreshToken)
        } catch (e: Exception) {
            throw AppException(
                AuthError.AUTH_OAUTH_UNAVAILABLE,
                "저장한 애플 토큰을 풀 수 없다. 암호화 키가 바뀌었는지 본다(CREDENTIAL_ENCRYPTION_KEY): " +
                    "step=연결 끊기, cause=${causeName(e)}",
            )
        }
        call("연결 끊기") {
            post("/auth/revoke", token.clientId, "token" to refreshToken, "token_type_hint" to "refresh_token")
                .toBodilessEntity()
        }
    }

    override fun readNotification(payload: String): AppleNotification {
        requireConfigured()
        val events = eventsOf(verifier.verifyNotification(payload).getClaim("events"))
        val userId = events["sub"] as? String
        if (userId.isNullOrBlank()) throw verifier.rejected("events")
        val type = when (events["type"]) {
            "consent-revoked" -> AppleNotificationType.CONSENT_REVOKED
            "account-deleted" -> AppleNotificationType.ACCOUNT_DELETED
            "email-disabled", "email-enabled" -> AppleNotificationType.EMAIL_CHANGED
            else -> AppleNotificationType.UNKNOWN
        }
        return AppleNotification(type, userId, occurredAt(events["event_time"]))
    }

    /** 실제 알림은 밀리초로 오는데 애플 문서의 예시는 초라 둘 다 읽는다. 없거나 숫자가 아니면 null 이다. */
    private fun occurredAt(eventTime: Any?): Instant? {
        val value = (eventTime as? Number)?.toLong()?.takeIf { it > 0 } ?: return null
        return if (value < MIN_EPOCH_MILLIS) Instant.ofEpochSecond(value) else Instant.ofEpochMilli(value)
    }

    /** 실제 알림의 `events` 는 JSON 문자열이다. 애플 문서에는 객체로 적혀 있어 객체도 읽는다. */
    private fun eventsOf(claim: Any?): Map<*, *> = when (claim) {
        is Map<*, *> -> claim
        is String -> runCatching { JSON.readValue(claim, Map::class.java) }.getOrNull()
        else -> null
    } ?: emptyMap<String, Any>()

    private fun exchange(authorization: OAuthAuthorization.Web, clientId: String): AppleTokens {
        val response = call("토큰 발급", ::invalidAuthorizationCode) {
            post(
                "/auth/token",
                clientId,
                "grant_type" to "authorization_code",
                "code" to authorization.code,
                "redirect_uri" to authorization.redirectUri,
            ).toEntity(AppleTokenResponse::class.java)
        }
        val refreshToken = response.body?.refreshToken
        val idToken = response.body?.idToken
        if (refreshToken.isNullOrBlank() || idToken.isNullOrBlank()) {
            throw AppException(
                AuthError.AUTH_OAUTH_UNAVAILABLE,
                "애플 응답에 값이 없다: step=토큰 발급, status=${response.statusCode.value()}",
            )
        }
        return AppleTokens(refreshToken, idToken)
    }

    /** 애플 공개 키(JWKS) 응답 본문. */
    private fun fetchKeys(): String = call("공개 키 조회") {
        restClient.get().uri("${properties.baseUrl}/auth/keys").retrieve().body(String::class.java).orEmpty()
    }

    private fun post(path: String, clientId: String, vararg values: Pair<String, String>): RestClient.ResponseSpec {
        val form = LinkedMultiValueMap<String, String>().apply {
            add("client_id", clientId)
            add(
                "client_secret",
                signingKey!!.clientSecret(properties.teamId, properties.keyId, clientId, clock.instant()),
            )
            values.forEach { (name, value) -> add(name, value) }
        }
        return restClient.post()
            .uri("${properties.baseUrl}$path")
            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
            .body(form)
            .retrieve()
    }

    /**
     * 토큰 발급에만 있는 규칙. 애플은 앱 정보 오류(`invalid_client`)도 400 으로 답해, 카카오처럼 상태로 가르지 않고 오류 종류로 가른다.
     * `invalid_grant` 만 인가 코드 탓이다. 나머지는 null 을 돌려 [call] 의 공통 규칙을 따른다.
     */
    private fun invalidAuthorizationCode(error: String?, reason: String): AppException? {
        if (error != "invalid_grant") return null
        return AppException(AuthError.AUTH_INVALID_OAUTH_CODE, "애플이 인가 코드를 거절했다: step=토큰 발급, $reason")
    }

    /**
     * 애플 호출의 오류를 내부 예외로 바꾸는 한 곳. 응답 오류는 먼저 그 호출에만 있는 규칙([classify])을 보고, null 이면 공통 매핑([ExternalErrors])을 따른다.
     * 상세에는 단계와 상태, 애플 오류 종류만 담는다.
     */
    private fun <T> call(
        step: String,
        classify: (error: String?, reason: String) -> AppException? = { _, _ -> null },
        block: () -> T,
    ): T = errors.call(
        onResponse = { e ->
            val status = e.statusCode.value()
            val error = readError(e.responseBodyAsByteArray)
            val reason = "status=$status, vendorType=$error"
            classify(error, reason) ?: errors.ofStatus(status, "step=$step, $reason")
        },
        onNoResponse = { e -> errors.unavailable("step=$step, cause=${causeName(e)}") },
        block = block,
    )

    private fun requireConfigured() {
        val identified = properties.webClientId.isNotBlank() && properties.appId.isNotBlank()
        if (signingKey != null && cipher != null && identified) return
        throw AppException(AuthError.AUTH_OAUTH_UNAVAILABLE, "애플 로그인 값이 비어 있어 처리할 수 없다(시작할 때 남긴 경고를 본다)")
    }

    companion object {
        private val errors =
            ExternalErrors(AuthError.AUTH_OAUTH_RATE_LIMITED, AuthError.AUTH_OAUTH_UNAVAILABLE, service = "애플")
        private val JSON: JsonMapper = JsonMapper.builder().build()

        /** 이보다 작은 시각은 초로 본다. 초로는 5138년, 밀리초로는 1973년이라 실제 알림에서 겹치지 않는다. */
        private const val MIN_EPOCH_MILLIS = 100_000_000_000L

        /** 애플 오류 종류로 받아들이는 모양. 이 모양이 아니면 로그에 남기지 않는다. */
        private val ERROR_VALUE = Regex("[A-Za-z0-9_.-]{1,64}")

        private fun readError(body: ByteArray): String? = runCatching { JSON.readTree(body) }.getOrNull()
            ?.get("error")?.takeIf { it.isString }?.stringValue()?.takeIf { ERROR_VALUE.matches(it) }
    }
}

private class AppleTokens(val refreshToken: String, val idToken: String)

@JsonIgnoreProperties(ignoreUnknown = true)
private data class AppleTokenResponse(
    @JsonProperty("refresh_token") val refreshToken: String?,
    @JsonProperty("id_token") val idToken: String?,
)
