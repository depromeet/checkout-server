package com.depromeet.checkout.infra.external.apple

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.member.AuthError
import com.depromeet.checkout.core.member.AuthProvider
import com.depromeet.checkout.core.member.MemberCredential
import com.depromeet.checkout.core.member.OAuthAuthorization
import org.junit.jupiter.api.Test
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class NoopAppleOAuthClientTest {
    private val client = NoopAppleOAuthClient()

    @Test
    fun `애플 로그인은 아직 지원하지 않는 방식으로 거절한다`() {
        val authorization = OAuthAuthorization.Web("apple-code", "https://web.example.com/auth/apple/callback")

        val e = assertFailsWith<AppException> { client.fetchUser(authorization) }

        assertEquals(AuthError.AUTH_PROVIDER_NOT_SUPPORTED, e.errorCode)
    }

    @Test
    fun `애플 연결 끊기를 성공으로 넘기지 않는다`() {
        val credential =
            MemberCredential.create(
                memberId = 1,
                AuthProvider.APPLE,
                "apple-user",
                Instant.parse("2026-12-23T03:00:00Z"),
            )

        val e = assertFailsWith<AppException> { client.unlink(credential) }

        assertEquals(AuthError.AUTH_PROVIDER_NOT_SUPPORTED, e.errorCode)
    }
}
