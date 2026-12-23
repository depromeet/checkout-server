package com.depromeet.checkout.core.member

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class OAuthAuthorizationTest {
    @Test
    fun `문자열로 바꿔도 인가 코드와 리다이렉트 URI 와 이름이 드러나지 않는다`() {
        val authorization = OAuthAuthorization.Web("auth-code", "https://web.example.com/auth/kakao/callback", "홍길동")

        val text = "$authorization"

        assertEquals("Web", text)
    }
}
