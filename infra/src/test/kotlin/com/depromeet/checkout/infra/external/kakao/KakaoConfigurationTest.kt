package com.depromeet.checkout.infra.external.kakao

import com.depromeet.checkout.core.auth.OAuthClient
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.core.env.StandardEnvironment
import org.springframework.core.env.SystemEnvironmentPropertySource
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@ExtendWith(OutputCaptureExtension::class)
class KakaoConfigurationTest {
    private val runner = ApplicationContextRunner().withUserConfiguration(KakaoConfiguration::class.java)

    @Test
    fun `dev 와 prod 에서는 카카오 앱 정보가 비어 있으면 기동하지 않는다`() {
        for (profile in listOf("dev", "prod")) {
            runner
                .withInitializer { it.environment.setActiveProfiles(profile) }
                .withPropertyValues("kakao.client-id=", "kakao.client-secret=s", "kakao.allowed-redirect-uris=r")
                .run { context -> assertNotNull(context.startupFailure, "$profile 프로필은 기동에 실패해야 한다") }
        }
    }

    @Test
    fun `dev 에서 카카오 앱 정보가 모두 있으면 기동한다`() {
        runner
            .withInitializer { it.environment.setActiveProfiles("dev") }
            .withPropertyValues("kakao.client-id=c", "kakao.client-secret=s", "kakao.allowed-redirect-uris=r")
            .run { context ->
                assertNull(context.startupFailure)
                assertNotNull(context.getBean(OAuthClient::class.java))
            }
    }

    @Test
    fun `dev 에서 허용 리다이렉트 URI 목록이 비어 있으면 기동하지 않는다`() {
        runner
            .withInitializer { it.environment.setActiveProfiles("dev") }
            .withPropertyValues("kakao.client-id=c", "kakao.client-secret=s", "kakao.allowed-redirect-uris=")
            .run { context -> assertNotNull(context.startupFailure) }
    }

    @Test
    fun `환경변수 KAKAO_ALLOWED_REDIRECT_URIS 를 쉼표로 나눠 허용 목록으로 받는다`() {
        val environment = StandardEnvironment().apply {
            propertySources.addFirst(
                SystemEnvironmentPropertySource(
                    StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                    mapOf("KAKAO_ALLOWED_REDIRECT_URIS" to "https://a.example.com/cb,http://localhost:3000/cb"),
                ),
            )
        }

        val properties = Binder.get(environment).bind("kakao", KakaoProperties::class.java).get()

        assertEquals(listOf("https://a.example.com/cb", "http://localhost:3000/cb"), properties.allowedRedirectUris)
    }

    @Test
    fun `local 에서는 카카오 앱 정보가 없어도 기동하고 경고를 남긴다`(output: CapturedOutput) {
        runner
            .withInitializer { it.environment.setActiveProfiles("local") }
            .run { context ->
                assertNull(context.startupFailure)
                assertNotNull(context.getBean(OAuthClient::class.java))
            }

        assertTrue(output.out.contains("카카오 로그인 앱 정보가 비어 있다"))
    }

    @Test
    fun `dev 와 prod 에서 어드민 키가 비어 있으면 기동하고 시작 때 경고를 남긴다`(output: CapturedOutput) {
        for (profile in listOf("dev", "prod")) {
            runner
                .withInitializer { it.environment.setActiveProfiles(profile) }
                .withPropertyValues("kakao.client-id=c", "kakao.client-secret=s", "kakao.allowed-redirect-uris=r")
                .run { context -> assertNull(context.startupFailure, "$profile 프로필은 기동해야 한다") }
        }

        assertEquals(2, output.out.split("카카오 어드민 키가 비어 있다").size - 1)
    }

    @Test
    fun `dev 에서 어드민 키가 있으면 어드민 키 경고를 남기지 않는다`(output: CapturedOutput) {
        runner
            .withInitializer { it.environment.setActiveProfiles("dev") }
            .withPropertyValues(
                "kakao.client-id=c",
                "kakao.client-secret=s",
                "kakao.allowed-redirect-uris=r",
                "kakao.admin-key=a",
            )
            .run { context -> assertNull(context.startupFailure) }

        assertTrue("카카오 어드민 키가 비어 있다" !in output.out)
    }
}
