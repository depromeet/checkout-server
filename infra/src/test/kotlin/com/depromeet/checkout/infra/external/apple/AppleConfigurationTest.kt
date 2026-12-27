package com.depromeet.checkout.infra.external.apple

import com.depromeet.checkout.core.auth.AppleLoginClient
import com.depromeet.checkout.infra.security.crypto.CredentialEncryptionProperties
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.core.env.StandardEnvironment
import org.springframework.core.env.SystemEnvironmentPropertySource
import java.time.Clock
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@ExtendWith(OutputCaptureExtension::class)
class AppleConfigurationTest {
    private val runner = ApplicationContextRunner()
        .withUserConfiguration(AppleConfiguration::class.java)
        .withBean(Clock::class.java, { Clock.systemUTC() })

    @Test
    fun `애플 값이 비어 있으면 dev 와 prod 는 기동하지 않고 빠진 이름을 알린다`() {
        for (profile in listOf("dev", "prod")) {
            runner
                .withInitializer { it.environment.setActiveProfiles(profile) }
                .withPropertyValues("apple.team-id=team")
                .run { context ->
                    val message = rootMessage(context.startupFailure)
                    assertTrue(
                        "(APPLE_KEY_ID, APPLE_PRIVATE_KEY, APPLE_WEB_CLIENT_ID, APPLE_APP_ID, " +
                            "APPLE_ALLOWED_REDIRECT_URIS, CREDENTIAL_ENCRYPTION_KEY)" in message,
                        "$profile: $message",
                    )
                }
        }
    }

    @Test
    fun `애플 값이 비어 있어도 local 은 기동하고 빠진 이름을 경고로 남긴다`(output: CapturedOutput) {
        runner
            .withInitializer { it.environment.setActiveProfiles("local") }
            .withPropertyValues("apple.team-id=team")
            .run { context ->
                assertNull(context.startupFailure)
                assertNotNull(context.getBean(AppleLoginClient::class.java))
            }

        assertTrue("(APPLE_KEY_ID, APPLE_PRIVATE_KEY, " in output.out)
    }

    @Test
    fun `키 모양이 틀리면 dev 와 prod 는 기동하지 않고 값은 알리지 않는다`(output: CapturedOutput) {
        for (profile in listOf("dev", "prod")) {
            runner
                .withInitializer { it.environment.setActiveProfiles(profile) }
                .withPropertyValues(
                    *VALID,
                    "apple.private-key=broken-key-marker",
                    "credential.encryption-key=short-marker",
                )
                .run { context ->
                    val failure = assertNotNull(context.startupFailure, profile)
                    assertTrue("(APPLE_PRIVATE_KEY, CREDENTIAL_ENCRYPTION_KEY)" in rootMessage(failure))
                    assertFalse("marker" in failure.stackTraceToString())
                }
        }
        assertFalse("marker" in output.out)
    }

    @Test
    fun `ES256 으로 서명할 수 없는 키면 읽을 수 없는 키로 본다`(output: CapturedOutput) {
        runner.withPropertyValues(*VALID, "apple.private-key=${AppleTestKeys.p384PrivateKeyBase64}")
            .run { context -> assertNull(context.startupFailure) }

        assertTrue("(APPLE_PRIVATE_KEY)" in output.out)
    }

    @Test
    fun `값이 모두 있으면 prod 도 경고 없이 기동한다`(output: CapturedOutput) {
        runner
            .withInitializer { it.environment.setActiveProfiles("prod") }
            .withPropertyValues(*VALID)
            .run { context -> assertNull(context.startupFailure) }

        assertFalse("애플 로그인 값" in output.out)
    }

    @Test
    fun `환경변수 이름으로 값을 받는다`() {
        val environment = StandardEnvironment().apply {
            propertySources.addFirst(
                SystemEnvironmentPropertySource(
                    StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                    mapOf(
                        "APPLE_TEAM_ID" to "team",
                        "APPLE_KEY_ID" to "key",
                        "APPLE_PRIVATE_KEY" to "p8",
                        "APPLE_WEB_CLIENT_ID" to "web",
                        "APPLE_APP_ID" to "app",
                        "APPLE_ALLOWED_REDIRECT_URIS" to "https://a.example.com/cb,https://b.example.com/cb",
                        "CREDENTIAL_ENCRYPTION_KEY" to "encryption",
                    ),
                ),
            )
        }

        val apple = Binder.get(environment).bind("apple", AppleProperties::class.java).get()
        val encryption = Binder.get(environment).bind("credential", CredentialEncryptionProperties::class.java).get()

        assertEquals(
            listOf("team", "key", "p8", "web", "app"),
            listOf(apple.teamId, apple.keyId, apple.privateKey, apple.webClientId, apple.appId),
        )
        assertEquals(listOf("https://a.example.com/cb", "https://b.example.com/cb"), apple.allowedRedirectUris)
        assertEquals("encryption", encryption.encryptionKey)
    }

    private fun rootMessage(failure: Throwable?): String =
        generateSequence(assertNotNull(failure)) { it.cause }.last().message.orEmpty()

    companion object {
        private val VALID = arrayOf(
            "apple.team-id=team",
            "apple.key-id=key",
            "apple.private-key=${AppleTestKeys.privateKeyBase64}",
            "apple.web-client-id=web",
            "apple.app-id=app",
            "apple.allowed-redirect-uris=https://web.example.com/auth/apple/callback",
            "credential.encryption-key=${AppleTestKeys.cipherKeyBase64}",
        )
    }
}
