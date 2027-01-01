package com.depromeet.checkout.core.link

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LinkSitesTest {
    private fun platformName(url: String) = LinkSites.platformName(url, FakeRegistrableDomains())

    @Test
    fun `도메인과 그 하위 도메인으로 플랫폼을 정한다`() {
        assertEquals(Platform.YOUTUBE, LinkSites.platformOf("youtu.be"))
        assertEquals(Platform.YOUTUBE, LinkSites.platformOf("m.youtube.com"))
        assertEquals(Platform.BLOG, LinkSites.platformOf("blog.naver.com"))
        assertEquals(Platform.BLOG, LinkSites.platformOf("abc.tistory.com"))
        assertEquals(Platform.NOTION, LinkSites.platformOf("team.notion.site"))
        assertEquals(Platform.OTHER, LinkSites.platformOf("example.com"))
    }

    @Test
    fun `도메인 이름을 포함하기만 한 다른 도메인은 그 플랫폼이 아니다`() {
        assertEquals(Platform.OTHER, LinkSites.platformOf("youtube.com.evil.xyz"))
        assertEquals(Platform.OTHER, LinkSites.platformOf("fakeyoutube.com"))
    }

    @Test
    fun `요청하지 않는 도메인과 그 하위 도메인을 가린다`() {
        assertTrue(LinkSites.isNotRequested("www.coupang.com"))
        assertTrue(LinkSites.isNotRequested("claude.site"))
        assertFalse(LinkSites.isNotRequested("fake-coupang.com"))
        assertFalse(LinkSites.isNotRequested("coupang.com.evil.xyz"))
    }

    @Test
    fun `표에 있는 도메인은 화면 이름을 준다`() {
        assertEquals("쿠팡", platformName("https://www.coupang.com/vp/products/1"))
        assertEquals("네이버 블로그", platformName("https://m.blog.naver.com/abc/1"))
        assertEquals("유튜브", platformName("https://youtu.be/abc"))
    }

    @Test
    fun `하위 도메인이 따로 표에 있으면 그 이름이 먼저다`() {
        assertEquals("네이버 뉴스", platformName("https://n.news.naver.com/article/1"))
        assertEquals("네이버 지도", platformName("https://map.naver.com/p/1"))
    }

    @Test
    fun `표에 없는 도메인은 등록 도메인의 이름 부분을 준다`() {
        assertEquals("example", platformName("https://www.example.co.kr/a"))
        assertEquals("example", platformName("https://blog.example.com/a"))
        assertEquals("example", platformName("https://m.shop.example.co.kr/a"))
    }

    @Test
    fun `하위 도메인마다 주인이 다른 접미사는 그 주인의 이름을 준다`() {
        assertEquals("user1", platformName("https://user1.github.io/post"))
    }

    @Test
    fun `표의 도메인을 흉내 낸 도메인은 실제 주인의 이름을 준다`() {
        assertEquals("evil", platformName("https://coupang.com.evil.xyz/a"))
        assertEquals("fake-coupang", platformName("https://fake-coupang.com/a"))
    }

    @Test
    fun `이름 부분이 표의 사이트와 같은데 표에 없는 도메인은 접미사까지 준다`() {
        assertEquals("coupang.shop", platformName("https://www.coupang.shop/a"))
        assertEquals("naver.xyz", platformName("https://event.naver.xyz/a"))
    }

    @Test
    fun `라틴 문자가 아닌 도메인은 퓨니코드 그대로 준다`() {
        // 키릴 문자 о 로 쓴 coupang
        assertEquals("xn--cupang-wqf", platformName("https://cоupang.com/a"))
    }

    @Test
    fun `등록 도메인을 정할 수 없으면 www 만 뗀 호스트를 준다`() {
        assertEquals("a.b.internal", platformName("https://www.a.b.internal/x"))
        assertEquals("github.io", platformName("https://github.io/x"))
    }

    @Test
    fun `IP 주소나 localhost 나 읽을 수 없는 주소는 이름이 없다`() {
        assertNull(platformName("http://127.0.0.1/a"))
        assertNull(platformName("http://[::1]/a"))
        assertNull(platformName("http://localhost:8080/a"))
        assertNull(platformName("http://[::1/a"))
    }

    @Test
    fun `지원하지 않는 링크는 사이트 이름이 제목이다`() {
        assertEquals("쿠팡", LinkSites.siteTitle("https://www.coupang.com/vp/products/1"))
        assertEquals("네이버 뉴스", LinkSites.siteTitle("https://n.news.naver.com/article/1"))
    }

    @Test
    fun `링크만 저장하는 곳과 수집하는 곳은 사이트 이름을 제목으로 주지 않는다`() {
        assertNull(LinkSites.siteTitle("https://www.instagram.com/p/abc"))
        assertNull(LinkSites.siteTitle("https://www.youtube.com/@channel"))
        assertNull(LinkSites.siteTitle("https://blog.naver.com/abc/1"))
        assertNull(LinkSites.siteTitle("https://example.com/a"))
    }

    @Test
    fun `인스타그램 게시물 · 릴스 주소에서 게시물 코드를 뽑는다`() {
        listOf(
            "https://www.instagram.com/p/DXtnrWFEt1z/",
            "https://instagram.com/p/DXtnrWFEt1z",
            "https://www.instagram.com/reel/DXtnrWFEt1z/?igsh=abc",
            "https://www.instagram.com/reels/DXtnrWFEt1z/",
            "https://www.instagram.com/some.one_1/p/DXtnrWFEt1z/",
            "https://www.instagram.com/some.one_1/reel/DXtnrWFEt1z/",
        ).forEach { assertEquals("DXtnrWFEt1z", LinkSites.instagramPostCode(it), it) }
    }

    @Test
    fun `게시물이 아닌 인스타그램 주소와 다른 사이트는 게시물 코드가 없다`() {
        listOf(
            "https://www.instagram.com/",
            "https://www.instagram.com/someone/",
            "https://www.instagram.com/someone/reels/",
            "https://www.instagram.com/stories/someone/3512345678901234567/",
            "https://www.instagram.com/reels/audio/1234567890/",
            "https://www.instagram.com/share/p/BAabcdefg/",
            "https://www.instagram.com/share/reel/BAabcdefg/",
            "https://www.instagram.com/explore/tags/cafe/",
            "https://www.instagram.com/p/",
            "https://www.instagram.com/p/DXtnrWFEt1z/liked_by/",
            "https://fakeinstagram.com/p/DXtnrWFEt1z/",
            "https://example.com/p/DXtnrWFEt1z/",
        ).forEach { assertNull(LinkSites.instagramPostCode(it), it) }
    }

    @Test
    fun `게시물을 받을 주소에는 아이디와 물음표 뒤 값이 없고 릴스는 릴스 주소로 남는다`() {
        assertEquals(
            "https://www.instagram.com/p/DXtnrWFEt1z/",
            LinkSites.instagramPostUrl("https://instagram.com/someone/p/DXtnrWFEt1z?igsh=abc#c"),
        )
        assertEquals(
            "https://www.instagram.com/reel/DXtnrWFEt1z/",
            LinkSites.instagramPostUrl("https://m.instagram.com/reels/DXtnrWFEt1z/"),
        )
        assertNull(LinkSites.instagramPostUrl("https://www.instagram.com/someone/"))
    }

    @Test
    fun `유튜브 영상 주소에서 영상 ID 를 뽑는다`() {
        listOf(
            "https://www.youtube.com/watch?v=abcdefghijk",
            "https://m.youtube.com/watch?feature=share&v=abcdefghijk",
            "https://youtu.be/abcdefghijk?t=90",
            "https://www.youtube.com/shorts/abcdefghijk",
            "https://www.youtube.com/live/abcdefghijk",
            "https://www.youtube.com/embed/abcdefghijk",
            "https://www.youtube.com/v/abcdefghijk&hl=en",
        ).forEach { assertEquals("abcdefghijk", LinkSites.youtubeVideoId(it), it) }
    }

    @Test
    fun `영상이 아닌 유튜브 주소는 영상 ID 가 없다`() {
        listOf(
            "https://www.youtube.com/@channel",
            "https://www.youtube.com/playlist?list=PL1",
            "https://www.youtube.com/embed/videoseries?list=PL1",
            "https://www.youtube.com/watch?v=short",
            "https://example.com/watch?v=abcdefghijk",
        ).forEach { assertNull(LinkSites.youtubeVideoId(it), it) }
    }

    @Test
    fun `네이버 블로그 글 주소를 모바일 주소로 바꾼다`() {
        listOf(
            "https://blog.naver.com/abc/223456",
            "https://m.blog.naver.com/abc/223456",
            "https://blog.naver.com/PostView.naver?blogId=abc&logNo=223456",
            "https://blog.naver.com/PostView.nhn?blogId=abc&logNo=223456",
            "https://blog.naver.com/abc?Redirect=Log&logNo=223456",
        ).forEach { assertEquals("https://m.blog.naver.com/abc/223456", LinkSites.naverBlogMobileUrl(it), it) }
    }

    @Test
    fun `네이버 블로그 모바일 주소는 스킴과 포트를 유지한다`() {
        assertEquals(
            "http://m.blog.naver.com:8080/abc/223456",
            LinkSites.naverBlogMobileUrl("http://blog.naver.com:8080/abc/223456"),
        )
    }

    @Test
    fun `네이버 블로그 글이 아닌 주소는 바꾸지 않는다`() {
        listOf(
            "https://blog.naver.com/abc",
            "https://blog.naver.com/BlogHome.naver?blogId=abc",
            "https://blog.naver.com/abc/12a",
            "https://blog.naver.com/PostView.naver?blogId=a/b&logNo=1",
            "https://cafe.naver.com/abc/1",
        ).forEach { assertNull(LinkSites.naverBlogMobileUrl(it), it) }
    }
}
