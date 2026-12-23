package com.depromeet.checkout.infra.external.tester

import com.depromeet.checkout.core.auth.OAuthAuthorization
import com.depromeet.checkout.core.auth.OAuthUser
import com.depromeet.checkout.core.member.AuthProvider
import org.junit.jupiter.api.Test
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import kotlin.test.assertEquals

class TesterOAuthClientTest {
    @Test
    fun `바깥 서비스를 부르지 않고 받은 테스트 회원을 그대로 돌려준다`() {
        val user = TesterOAuthClient().fetchUser(OAuthAuthorization.Web("tester-3", redirectUri = "", name = "테스터3"))

        assertEquals(OAuthUser(AuthProvider.TESTER, "tester-3", nickname = "테스터3", email = null), user)
    }

    @Test
    fun `테스트 회원의 제공자는 운영에 등록되지 않는다`() {
        assertEquals(0, registered("prod"))
        assertEquals(1, registered("dev"))
    }

    private fun registered(profile: String): Int = AnnotationConfigApplicationContext().use { context ->
        context.environment.setActiveProfiles(profile)
        context.register(TesterOAuthClient::class.java)
        context.refresh()
        context.getBeanNamesForType(TesterOAuthClient::class.java).size
    }
}
