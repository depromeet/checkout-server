package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.link.CollectLevel
import com.depromeet.checkout.core.link.Platform
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class SavedLinkTest {
    private fun normalized(url: String) = SavedLink.of(url).normalizedUrl

    private fun assertSameLink(a: String, b: String) = assertEquals(normalized(a), normalized(b), "$a / $b")

    private fun assertDifferentLink(a: String, b: String) = assertNotEquals(normalized(a), normalized(b), "$a / $b")

    @Test
    fun `추적용 값만 다른 주소는 같은 링크다`() {
        assertSameLink("https://a.com/p?id=1", "https://a.com/p?utm_source=x&id=1&utm_medium=y")
        assertSameLink("https://a.com/p", "https://a.com/p?fbclid=abc")
        assertSameLink("https://a.com/p", "https://a.com/p?gclid=abc")
    }

    @Test
    fun `http 와 https 만 다른 주소는 같은 링크다`() {
        assertSameLink("http://a.com/p", "https://a.com/p")
    }

    @Test
    fun `www 만 다른 주소는 같은 링크다`() {
        assertSameLink("https://www.a.com/p", "https://a.com/p")
    }

    @Test
    fun `주소 끝 슬래시만 다른 주소는 같은 링크다`() {
        assertSameLink("https://a.com/p/", "https://a.com/p")
        assertSameLink("https://a.com/", "https://a.com")
    }

    @Test
    fun `샵 뒤만 다른 주소는 같은 링크다`() {
        assertSameLink("https://a.com/p#section", "https://a.com/p")
    }

    @Test
    fun `호스트의 대소문자와 기본 포트만 다른 주소는 같은 링크다`() {
        assertSameLink("https://A.com:443/p", "https://a.com/p")
        assertSameLink("http://a.com:80/p", "https://a.com/p")
    }

    @Test
    fun `스킴의 기본 포트가 아닌 포트는 다른 링크다`() {
        assertDifferentLink("https://a.com:80/p", "https://a.com/p")
        assertDifferentLink("http://a.com:443/p", "https://a.com/p")
    }

    @Test
    fun `IPv6 주소는 대괄호를 지켜 포트와 섞이지 않는다`() {
        assertDifferentLink("https://[2001:db8::1]:8080/a", "https://[2001:db8::1:8080]/a")
        assertEquals("https://[2001:db8::1]:8080/a", normalized("http://[2001:DB8::1]:8080/a"))
    }

    @Test
    fun `네이버 블로그 모바일 주소와 PC 주소는 같은 링크다`() {
        assertSameLink("https://m.blog.naver.com/abc/223456", "https://blog.naver.com/abc/223456")
        assertSameLink(
            "https://blog.naver.com/PostView.naver?blogId=abc&logNo=223456",
            "https://blog.naver.com/abc/223456",
        )
    }

    @Test
    fun `유튜브 짧은 주소와 모바일 주소는 같은 링크다`() {
        assertSameLink("https://youtu.be/abcdefghijk", "https://www.youtube.com/watch?v=abcdefghijk")
        assertSameLink("https://m.youtube.com/watch?v=abcdefghijk", "https://www.youtube.com/watch?v=abcdefghijk")
        assertSameLink("https://youtu.be/abcdefghijk?si=share", "https://www.youtube.com/watch?v=abcdefghijk")
    }

    @Test
    fun `유튜브 시작 시점만 다른 주소는 같은 링크다`() {
        assertSameLink("https://youtu.be/abcdefghijk?t=90", "https://www.youtube.com/watch?v=abcdefghijk&t=30")
        assertSameLink("https://www.youtube.com/watch?v=abcdefghijk&start=90", "https://youtu.be/abcdefghijk")
    }

    @Test
    fun `단축 링크와 원래 주소는 다른 링크다`() {
        assertDifferentLink("https://bit.ly/abc", "https://a.com/p")
        assertDifferentLink("https://naver.me/abc", "https://blog.naver.com/abc/223456")
    }

    @Test
    fun `추적용이 아닌 값이 다른 주소는 다른 링크다`() {
        assertDifferentLink("https://a.com/p?id=1", "https://a.com/p?id=2")
        assertDifferentLink("https://a.com/p?id=1", "https://a.com/p")
    }

    @Test
    fun `경로의 대소문자가 다른 주소는 다른 링크다`() {
        assertDifferentLink("https://a.com/P", "https://a.com/p")
    }

    @Test
    fun `정규화한 주소의 해시는 16진수 64자다`() {
        val link = SavedLink.of("https://a.com/p")

        assertEquals(64, link.normalizedUrlHash.length)
        assertEquals(link.normalizedUrlHash, SavedLink.of("http://www.a.com/p/").normalizedUrlHash)
    }

    @Test
    fun `원래 주소는 사용자가 넣은 그대로 둔다`() {
        assertEquals("http://www.a.com/p/?utm_source=x", SavedLink.of("http://www.a.com/p/?utm_source=x").originalUrl)
    }

    @Test
    fun `유튜브 영상의 시작 시점을 초로 저장한다`() {
        assertEquals(90, SavedLink.of("https://youtu.be/abcdefghijk?t=90").videoStartSeconds)
        assertEquals(90, SavedLink.of("https://youtu.be/abcdefghijk?t=90s").videoStartSeconds)
        assertEquals(90, SavedLink.of("https://youtu.be/abcdefghijk?t=1m30s").videoStartSeconds)
        assertEquals(3723, SavedLink.of("https://youtu.be/abcdefghijk?t=1h2m3s").videoStartSeconds)
        assertEquals(45, SavedLink.of("https://www.youtube.com/watch?v=abcdefghijk&start=45").videoStartSeconds)
    }

    @Test
    fun `읽을 수 없는 시작 시점이나 유튜브 영상이 아닌 주소의 시작 시점은 저장하지 않는다`() {
        assertNull(SavedLink.of("https://youtu.be/abcdefghijk?t=abc").videoStartSeconds)
        assertNull(SavedLink.of("https://youtu.be/abcdefghijk?t=99999999999").videoStartSeconds)
        assertNull(SavedLink.of("https://a.com/p?t=90").videoStartSeconds)
        assertNull(SavedLink.of("https://www.youtube.com/@channel?t=90").videoStartSeconds)
    }

    @Test
    fun `플랫폼과 수집 수준을 주소로 정한다`() {
        assertEquals(
            Platform.YOUTUBE to CollectLevel.AUTO,
            SavedLink.of("https://youtu.be/abcdefghijk").let {
                it.platform to
                    it.collectLevel
            },
        )
        assertEquals(
            Platform.YOUTUBE to CollectLevel.LINK_MEMO,
            SavedLink.of("https://www.youtube.com/@ch").let {
                it.platform to
                    it.collectLevel
            },
        )
        assertEquals(
            Platform.BLOG to CollectLevel.AUTO,
            SavedLink.of("https://blog.naver.com/abc/1").let {
                it.platform to
                    it.collectLevel
            },
        )
        assertEquals(
            Platform.OTHER to CollectLevel.LINK_MEMO,
            SavedLink.of("https://www.instagram.com/someone/").let {
                it.platform to
                    it.collectLevel
            },
        )
        assertEquals(
            Platform.OTHER to CollectLevel.LINK_MEMO,
            SavedLink.of("https://www.coupang.com/vp/1").let {
                it.platform to
                    it.collectLevel
            },
        )
        assertEquals(
            Platform.OTHER to CollectLevel.AUTO,
            SavedLink.of("https://example.com/a").let {
                it.platform to
                    it.collectLevel
            },
        )
    }

    @Test
    fun `인스타그램 게시물 · 릴스는 원문을 받아 정리한다`() {
        val post = SavedLink.of("https://www.instagram.com/p/DXtnrWFEt1z/")
        val reel = SavedLink.of("https://www.instagram.com/reel/DXtnrWFEt1z/")

        assertEquals(
            List(2) { Platform.OTHER to CollectLevel.AUTO },
            listOf(post, reel).map {
                it.platform to
                    it.collectLevel
            },
        )
        assertNull(post.title)
    }

    @Test
    fun `같은 인스타그램 게시물의 주소는 모양이 달라도 같은 링크다`() {
        val post = "https://www.instagram.com/p/DXtnrWFEt1z/"

        assertEquals("https://instagram.com/p/DXtnrWFEt1z", normalized(post))
        assertSameLink(post, "https://www.instagram.com/reel/DXtnrWFEt1z/")
        assertSameLink(post, "https://www.instagram.com/reels/DXtnrWFEt1z")
        assertSameLink(post, "https://www.instagram.com/p/DXtnrWFEt1z/?img_index=3&igsh=abc")
        assertSameLink(post, "https://www.instagram.com/someone/p/DXtnrWFEt1z/")
    }

    @Test
    fun `게시물 코드의 대소문자가 다르면 다른 링크다`() {
        assertDifferentLink("https://www.instagram.com/p/DXtnrWFEt1z/", "https://www.instagram.com/p/dxtnrwfet1z/")
    }

    @Test
    fun `지원하지 않는 링크는 사이트 이름을 제목으로 정한다`() {
        assertEquals("쿠팡", SavedLink.of("https://www.coupang.com/vp/1").title)
        assertNull(SavedLink.of("https://www.instagram.com/p/1").title)
        assertNull(SavedLink.of("https://example.com/a").title)
    }

    @Test
    fun `호스트를 읽을 수 없는 주소는 링크를 찾을 수 없다`() {
        listOf(
            "https://[::1/a",
            "https://:80/a",
            "https://user@/a",
            "https://exa<mple.com/x",
            "https://a b.com/x",
        ).forEach {
            val e = assertFailsWith<AppException>(it) { SavedLink.of(it) }

            assertEquals(ItemError.ITEM_INVALID_URL, e.errorCode)
        }
    }
}
