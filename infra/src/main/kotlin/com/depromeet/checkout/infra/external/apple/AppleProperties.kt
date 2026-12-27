package com.depromeet.checkout.infra.external.apple

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * 애플 로그인 설정. 값은 환경변수로만 받고(docs/deployment.md), [teamId] 말고는 환경마다 다르다.
 * 비어 있을 때의 처리는 [AppleConfiguration] 이 정한다.
 */
@ConfigurationProperties("apple")
data class AppleProperties(
    val teamId: String = "",
    /** 애플에서 받은 `.p8` 키의 Key ID. */
    val keyId: String = "",
    /** `.p8` 파일 전체를 base64 한 줄로 바꾼 값(APPLE_PRIVATE_KEY). 여러 줄 값은 `.env` 에 넣을 수 없다. */
    val privateKey: String = "",
    /** 웹 로그인용 Services ID(APPLE_WEB_CLIENT_ID). 앱의 Bundle ID 가 아니다. 이 값에 발급한 신원 토큰만 받는다. */
    val webClientId: String = "",
    /** Services ID 가 묶인 앱의 App ID(Bundle ID, APPLE_APP_ID). 애플은 웹 로그인 사용자의 서버 알림도 이 값 앞으로 보낸다. */
    val appId: String = "",
    /**
     * 로그인 요청의 리다이렉트 URI 로 받을 수 있는 웹 콜백 주소. 환경변수 APPLE_ALLOWED_REDIRECT_URIS 에 쉼표로 구분해 넣는다.
     * 애플 콘솔의 Services ID 에 등록한 Return URL 과 같아야 한다.
     */
    val allowedRedirectUris: List<String> = emptyList(),
    val baseUrl: String = "https://appleid.apple.com",
    val connectTimeout: Duration = Duration.ofSeconds(3),
    val readTimeout: Duration = Duration.ofSeconds(5),
) {
    fun hasAllowedRedirectUri(): Boolean = allowedRedirectUris.any { it.isNotBlank() }

    /** 카카오와 같이 글자 그대로 같을 때만 받는다. */
    fun isAllowedRedirectUri(redirectUri: String): Boolean =
        redirectUri.isNotBlank() && redirectUri in allowedRedirectUris
}
