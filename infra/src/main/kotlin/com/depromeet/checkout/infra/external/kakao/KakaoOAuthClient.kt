package com.depromeet.checkout.infra.external.kakao

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.common.error.causeName
import com.depromeet.checkout.core.member.AuthError
import com.depromeet.checkout.core.member.AuthProvider
import com.depromeet.checkout.core.member.MemberCredential
import com.depromeet.checkout.core.member.OAuthAuthorization
import com.depromeet.checkout.core.member.OAuthClient
import com.depromeet.checkout.core.member.OAuthUser
import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty
import org.slf4j.LoggerFactory
import org.springframework.http.MediaType
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.util.LinkedMultiValueMap
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import org.springframework.web.client.RestClientResponseException
import tools.jackson.databind.json.JsonMapper
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.http.HttpClient

/**
 * 카카오 로그인. 인가 코드 → 카카오 토큰 → 사용자 정보 순서로 호출한다. 탈퇴할 때는 어드민 키로 연결을 끊는다.
 * 카카오 응답 DTO 는 이 파일 밖으로 내보내지 않고 [OAuthUser] 로 바꿔 돌려준다.
 * 실패는 로그로 남기지 않고 사유(단계 · 상태 · 카카오 오류 종류 · 코드)를 [AppException.detail] 에 담는다.
 * 받는 쪽(API 의 GlobalExceptionHandler)이 요청 정보와 함께 한 줄로 남긴다.
 */
class KakaoOAuthClient(private val properties: KakaoProperties) : OAuthClient {
    override val provider = AuthProvider.KAKAO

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
        // local 에서는 앱 정보 없이도 뜬다(KakaoConfiguration). 이때는 카카오를 부르지 않고 실패시킨다.
        if (!properties.isConfigured()) {
            throw AppException(
                AuthError.AUTH_OAUTH_UNAVAILABLE,
                "카카오 앱 정보가 비어 있어 로그인할 수 없다(KAKAO_CLIENT_ID, KAKAO_CLIENT_SECRET, KAKAO_ALLOWED_REDIRECT_URIS)",
            )
        }
        if (!properties.isAllowedRedirectUri(authorization.redirectUri)) {
            // 요청 값은 상세에 넣지 않는다. 사용자가 보낸 값이라 로그에 무엇이 들어올지 모른다.
            throw AppException(AuthError.AUTH_REDIRECT_URI_NOT_ALLOWED, "카카오 리다이렉트 URI 가 허용 목록에 없다")
        }
        val accessToken = requestToken(authorization)
        return requestUser(accessToken).toOAuthUser()
    }

    /**
     * 어드민 키와 로그인 수단의 카카오 회원번호로 연결을 끊는다(`POST /v1/user/unlink`). 어드민 키가 없으면(local) 부르지 않고 경고만 남긴다.
     * 앱과 연결되지 않은 계정(400, 카카오 코드 -101)은 이미 끊긴 것으로 보고 성공으로 끝낸다. 오류가 아니라 성공으로 돌려야 해서
     * [call] 이 아니라 상태 처리기에서 가른다. 그 밖의 실패는 [call] 의 공통 규칙을 따른다(429 는 호출 한도 초과).
     * 연결은 끊었는데 탈퇴 저장이 실패해 다시 요청한 경우가 여기에 걸린다.
     */
    override fun unlink(credential: MemberCredential) {
        if (!properties.isUnlinkConfigured()) {
            log.warn("카카오 어드민 키가 비어 있어 연결 끊기를 건너뛴다(KAKAO_ADMIN_KEY)")
            return
        }
        val form = LinkedMultiValueMap<String, String>().apply {
            add("target_id_type", "user_id")
            add("target_id", credential.providerUserId)
        }
        call("연결 끊기") {
            restClient.post()
                .uri("${properties.apiBaseUrl}/v1/user/unlink")
                .header("Authorization", "KakaoAK ${properties.adminKey}")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form)
                .retrieve()
                .onStatus({ it.value() == 400 }) { _, res ->
                    // 본문은 오류 코드만 읽고 남기지 않는다. 핸들러가 예외 없이 끝나면 정상 응답으로 처리된다.
                    val code = runCatching { res.body.use { ERROR_JSON.readTree(it).get("code")?.asInt() } }
                        .getOrNull()
                    if (code != NOT_LINKED_USER) throw unavailable("연결 끊기", "status=400, vendorCode=$code")
                    log.info("카카오 연결 끊기를 이미 앱과 연결되지 않은 계정이라 성공으로 끝낸다: vendorCode={}", code)
                }
                .toBodilessEntity()
        }
    }

    private fun requestToken(authorization: OAuthAuthorization.Web): String {
        val form = LinkedMultiValueMap<String, String>().apply {
            add("grant_type", "authorization_code")
            add("client_id", properties.clientId)
            add("client_secret", properties.clientSecret)
            add("redirect_uri", authorization.redirectUri)
            add("code", authorization.code)
        }
        val response = call("토큰 발급", ::invalidAuthorizationCode) {
            restClient.post()
                .uri("${properties.authBaseUrl}/oauth/token")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form)
                .retrieve()
                .toEntity(KakaoTokenResponse::class.java)
        }
        return response.body?.accessToken ?: throw emptyResponse("토큰 발급", response.statusCode.value())
    }

    /**
     * 토큰 발급에만 있는 규칙. 만료·재사용·리다이렉트 URI 불일치처럼 인가 코드를 쓸 수 없는 4xx 는 [AuthError.AUTH_INVALID_OAUTH_CODE] 다.
     * 401(클라이언트 시크릿 등 앱 정보 오류)은 우리 설정 문제라 인가 코드 탓으로 돌리지 않는다. 401 · 429 · 5xx 는 null 을 돌려 [call] 의 공통 규칙을 따른다.
     */
    private fun invalidAuthorizationCode(status: Int, reason: String): AppException? {
        if (status !in CLIENT_ERRORS || status == UNAUTHORIZED || status == TOO_MANY_REQUESTS) return null
        return AppException(AuthError.AUTH_INVALID_OAUTH_CODE, "카카오가 인가 코드를 거절했다: step=토큰 발급, $reason")
    }

    private fun requestUser(accessToken: String): KakaoUserResponse {
        val response = call("사용자 조회") {
            restClient.get()
                .uri("${properties.apiBaseUrl}/v2/user/me")
                .header("Authorization", "Bearer $accessToken")
                .retrieve()
                .toEntity(KakaoUserResponse::class.java)
        }
        return response.body ?: throw emptyResponse("사용자 조회", response.statusCode.value())
    }

    /**
     * 카카오 호출의 오류를 내부 예외로 바꾸는 한 곳. 이미 바꾼 [AppException] 은 그대로 던진다.
     * 응답 오류는 먼저 그 호출에만 있는 규칙([classify])을 보고, null 이면 공통 규칙을 따른다.
     * 공통 규칙: 429 는 어느 호출이든 호출 한도 초과([AuthError.AUTH_OAUTH_RATE_LIMITED]), 그 밖의 응답 오류와 응답 시간 초과 · 연결 실패는 연동 실패다.
     * 원인 예외는 붙이지 않고 상태와 카카오 오류 종류 · 코드만 남긴다. 원인의 메시지에 카카오 응답 본문이 들어 있어 에러 로그에 그대로 찍히기 때문이다.
     */
    private fun <T> call(
        step: String,
        classify: (status: Int, reason: String) -> AppException? = { _, _ -> null },
        block: () -> T,
    ): T = try {
        block()
    } catch (e: AppException) {
        throw e
    } catch (e: RestClientResponseException) {
        val status = e.statusCode.value()
        val reason = readKakaoError(ByteArrayInputStream(e.responseBodyAsByteArray)).describe(status)
        throw classify(status, reason)
            ?: if (status == TOO_MANY_REQUESTS) rateLimited(step, reason) else unavailable(step, reason)
    } catch (e: RestClientException) {
        throw unavailable(step, "cause=${causeName(e)}")
    }

    /** 카카오 호출 한도 초과. 사용자가 너무 자주 시도한 것이라 응답은 503 이어도 받는 쪽이 경고로만 남긴다(장애 경보에 넣지 않음). */
    private fun rateLimited(step: String, reason: String) =
        AppException(AuthError.AUTH_OAUTH_RATE_LIMITED, "카카오 호출 한도를 넘었다: step=$step, $reason")

    private fun unavailable(step: String, reason: String) =
        AppException(AuthError.AUTH_OAUTH_UNAVAILABLE, "카카오 호출이 실패했다: step=$step, $reason")

    private fun emptyResponse(step: String, status: Int) =
        AppException(AuthError.AUTH_OAUTH_UNAVAILABLE, "카카오 응답에 값이 없다: step=$step, status=$status")

    companion object {
        private val log = LoggerFactory.getLogger(KakaoOAuthClient::class.java)

        /** 카카오 오류 코드: 해당 앱에 카카오계정 연결이 완료되지 않은 사용자. */
        private const val NOT_LINKED_USER = -101

        private const val UNAUTHORIZED = 401
        private const val TOO_MANY_REQUESTS = 429
        private val CLIENT_ERRORS = 400..499

        private val ERROR_JSON: JsonMapper = JsonMapper.builder().build()

        /** 카카오 오류 값으로 받아들이는 모양. 이 모양이 아니면 로그에 남기지 않는다(본문이 엉뚱한 값을 담아도 로그로 새지 않게). */
        private val ERROR_VALUE = Regex("[A-Za-z0-9_.-]{1,64}")

        /**
         * 카카오 오류 본문에서 오류 종류(`error`)와 코드(`error_code`)만 읽는다.
         * 토큰 발급은 `{"error":"invalid_grant","error_description":"...","error_code":"KOE320"}` 모양이고, 다른 API 는 이 필드가 없으면 null 이다.
         */
        private fun readKakaoError(body: InputStream): KakaoError {
            val json = runCatching { ERROR_JSON.readTree(body) }.getOrNull()
            fun field(name: String): String? =
                json?.get(name)?.takeIf { it.isString }?.stringValue()?.takeIf { ERROR_VALUE.matches(it) }
            return KakaoError(field("error"), field("error_code"))
        }
    }
}

/** 카카오 오류의 종류(`error`)와 코드(`error_code`, KOE…). 읽지 못했거나 모양이 다르면 null 이다. */
private data class KakaoError(val error: String?, val errorCode: String?) {
    /** 예외 상세에 남길 문구. 상태와 오류 종류 · 코드만 담는다. */
    fun describe(status: Int) = "status=$status, vendorType=$error, vendorCode=$errorCode"
}

@JsonIgnoreProperties(ignoreUnknown = true)
private data class KakaoTokenResponse(@JsonProperty("access_token") val accessToken: String?)

@JsonIgnoreProperties(ignoreUnknown = true)
private data class KakaoUserResponse(val id: Long, @JsonProperty("kakao_account") val kakaoAccount: KakaoAccount?) {
    fun toOAuthUser() = OAuthUser(
        provider = AuthProvider.KAKAO,
        providerUserId = id.toString(),
        nickname = kakaoAccount?.profile?.nickname,
        email = kakaoAccount?.email,
    )
}

@JsonIgnoreProperties(ignoreUnknown = true)
private data class KakaoAccount(val profile: KakaoProfile?, val email: String?)

@JsonIgnoreProperties(ignoreUnknown = true)
private data class KakaoProfile(val nickname: String?)
