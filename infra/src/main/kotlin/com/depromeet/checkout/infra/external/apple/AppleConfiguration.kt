package com.depromeet.checkout.infra.external.apple

import com.depromeet.checkout.infra.security.crypto.CredentialCipher
import com.depromeet.checkout.infra.security.crypto.CredentialEncryptionProperties
import org.slf4j.LoggerFactory
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.env.Environment
import org.springframework.core.env.Profiles
import java.time.Clock

/**
 * 애플 로그인 값이 비어 있거나 키를 읽을 수 없으면 카카오처럼 dev·prod 는 기동을 멈추고, 그 밖(local)은 경고만 남기고 뜬다.
 * local 에서는 애플 로그인 · 연결 끊기 · 알림만 실패하고 카카오 로그인은 그대로 된다.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(AppleProperties::class, CredentialEncryptionProperties::class)
class AppleConfiguration {
    @Bean
    fun appleOAuthClient(
        properties: AppleProperties,
        encryption: CredentialEncryptionProperties,
        clock: Clock,
        environment: Environment,
    ): AppleOAuthClient {
        val signingKey = runCatching { AppleSigningKey.fromBase64(properties.privateKey) }.getOrNull()
        val cipher = runCatching { CredentialCipher.fromBase64(encryption.encryptionKey) }.getOrNull()
        val missing = listOfNotNull(
            "APPLE_TEAM_ID".takeIf { properties.teamId.isBlank() },
            "APPLE_KEY_ID".takeIf { properties.keyId.isBlank() },
            "APPLE_PRIVATE_KEY".takeIf { signingKey == null },
            "APPLE_WEB_CLIENT_ID".takeIf { properties.webClientId.isBlank() },
            "APPLE_APP_ID".takeIf { properties.appId.isBlank() },
            "APPLE_ALLOWED_REDIRECT_URIS".takeIf { !properties.hasAllowedRedirectUri() },
            "CREDENTIAL_ENCRYPTION_KEY".takeIf { cipher == null },
        )
        if (missing.isEmpty()) return AppleOAuthClient(properties, signingKey, cipher, clock)
        // 이름만 남긴다. 읽지 못한 키의 예외 메시지에는 값이 섞일 수 있다.
        val names = missing.joinToString()
        check(!environment.acceptsProfiles(Profiles.of("dev | prod"))) { "애플 로그인 값이 비어 있거나 읽을 수 없다($names)" }
        log.warn("애플 로그인 값이 비어 있거나 읽을 수 없다. 애플 로그인 · 연결 끊기 · 알림은 실패한다({})", names)
        return AppleOAuthClient(properties, null, null, clock)
    }

    companion object {
        private val log = LoggerFactory.getLogger(AppleConfiguration::class.java)
    }
}
