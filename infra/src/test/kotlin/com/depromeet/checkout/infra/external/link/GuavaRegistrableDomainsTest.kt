package com.depromeet.checkout.infra.external.link

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class GuavaRegistrableDomainsTest {
    private val domains = GuavaRegistrableDomains()

    @Test
    fun `하위 도메인을 떼고 공용 접미사 바로 아래 이름을 준다`() {
        assertEquals("example.com", domains.registrableDomain("blog.example.com"))
        assertEquals("example.com", domains.registrableDomain("www.example.com"))
        assertEquals("example.co.kr", domains.registrableDomain("m.shop.example.co.kr"))
        assertEquals("example.co.uk", domains.registrableDomain("a.example.co.uk"))
    }

    @Test
    fun `표의 도메인을 흉내 낸 도메인은 실제 주인 도메인을 준다`() {
        assertEquals("evil.xyz", domains.registrableDomain("coupang.com.evil.xyz"))
        assertEquals("fake-coupang.com", domains.registrableDomain("fake-coupang.com"))
    }

    @Test
    fun `하위 도메인마다 주인이 다른 접미사는 그 주인의 도메인을 준다`() {
        assertEquals("user1.github.io", domains.registrableDomain("user1.github.io"))
        assertEquals("abc.blogspot.com", domains.registrableDomain("abc.blogspot.com"))
    }

    @Test
    fun `퓨니코드 도메인도 계산한다`() {
        assertEquals("xn--cupang-wqf.com", domains.registrableDomain("www.xn--cupang-wqf.com"))
    }

    @Test
    fun `공용 접미사 자체나 모르는 접미사나 도메인 이름이 아닌 값은 null 이다`() {
        assertNull(domains.registrableDomain("co.kr"))
        assertNull(domains.registrableDomain("github.io"))
        assertNull(domains.registrableDomain("a.b.internal"))
        assertNull(domains.registrableDomain("a..com"))
        assertNull(domains.registrableDomain(""))
    }
}
