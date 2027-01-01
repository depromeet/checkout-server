package com.depromeet.checkout.infra.external.link

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.link.CollectLevel
import com.depromeet.checkout.core.link.FetchMiss
import com.depromeet.checkout.core.link.LinkError
import com.depromeet.checkout.core.link.Platform
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okio.Buffer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 인스타그램 게시물 · 릴스 읽기와 대표 이미지 내려받기. 인스타그램의 robots.txt 는 실제처럼 모두 막아 둔다. */
class InstagramPostFetchTest {
    private val web = MockWebServer()
    private val pages = RobotsTxtDispatcher()
    private val dns = FakeDnsResolver()
    private lateinit var fetcher: HttpLinkContentFetcher

    @BeforeEach
    fun setUp() {
        pages.robots = MockResponse.Builder().code(200).setHeader("Content-Type", "text/plain")
            .body("User-agent: *\nDisallow: /").build()
        web.dispatcher = pages
        web.start()
        fetcher = HttpLinkContentFetcher(
            LinkFetchProperties(userAgent = "TestBot/1.0"),
            dnsResolver = dns,
            localServerPorts = setOf(web.port),
        )
    }

    @AfterEach
    fun tearDown() = web.close()

    @Test
    fun `게시물은 robots_txt 를 확인하지 않고 한 번 읽어 글과 대표 이미지 주소를 돌려준다`() {
        web.enqueue(post(title = POST_TITLE, description = POST_DESCRIPTION))

        val result = fetcher.fetch(localUrl("www.instagram.com/p/DXtnrWFEt1z/"))

        assertNull(result.miss)
        assertTrue(result.instagramPost)
        assertEquals(Platform.OTHER to CollectLevel.AUTO, result.platform to result.collectLevel)
        assertEquals("성수동 카페 다녀왔어요\n라떼가 \"진짜\" 맛있음", result.body)
        assertEquals("https://scontent.cdninstagram.com/v/1.jpg?a=1&b=2", result.ogImageUrl)
        assertEquals(1 to 0, pages.pageRequests to pages.robotsRequests)
    }

    @Test
    fun `제목은 글을 뗀 미리보기 제목이고 아이디 · 좋아요 수가 든 설명은 돌려주지 않는다`() {
        web.enqueue(post(title = POST_TITLE, description = POST_DESCRIPTION))

        val result = fetcher.fetch(localUrl("www.instagram.com/p/DXtnrWFEt1z/"))

        assertEquals("홍길동 (GILDONG) on Instagram", result.title)
        assertEquals(null to null, result.author to result.description)
    }

    @Test
    fun `아이디와 물음표 뒤 값을 뺀 주소로 요청하고 그 주소를 돌려준다`() {
        web.enqueue(post(title = POST_TITLE, description = POST_DESCRIPTION))

        val result = fetcher.fetch(localUrl("instagram.com/gildong.h/reel/DXtnrWFEt1z/?igsh=abc"))

        val request = assertNotNull(web.takeRequest(1, TimeUnit.SECONDS))
        assertEquals("www.instagram.com" to "/reel/DXtnrWFEt1z/", request.url.host to request.target)
        assertEquals("TestBot/1.0", request.headers["User-Agent"])
        assertEquals(localUrl("www.instagram.com/reel/DXtnrWFEt1z/"), result.finalUrl)
    }

    @Test
    fun `단축 주소에서 넘어온 게시물도 읽는다`() {
        pages.robotsByHost["bit.ly"] = MockResponse.Builder().code(404).build()
        web.enqueue(redirect(localUrl("www.instagram.com/p/DXtnrWFEt1z/?igsh=abc")))
        web.enqueue(post(title = POST_TITLE, description = POST_DESCRIPTION))

        val result = fetcher.fetch(localUrl("bit.ly/3abcXYZ"))

        assertTrue(result.instagramPost)
    }

    @Test
    fun `방향 표시 문자가 섞여 있어도 글만 뽑는다`() {
        web.enqueue(
            post(
                title = "홍길동 on Instagram\u200e: \u200e&quot;본문&quot;",
                description = "1 likes, 2 comments - gildong on May 12, 2026\u200e: \u200e&quot;본문&quot;. ",
            ),
        )

        val result = fetcher.fetch(localUrl("www.instagram.com/p/DXtnrWFEt1z/"))

        assertEquals("홍길동 on Instagram" to "본문", result.title to result.body)
    }

    @Test
    fun `설명에서 글을 찾지 못하면 제목의 글을 쓴다`() {
        web.enqueue(post(title = "홍길동 on Instagram: &quot;제목의 글&quot;", description = null))

        val result = fetcher.fetch(localUrl("www.instagram.com/p/DXtnrWFEt1z/"))

        assertEquals("홍길동 on Instagram" to "제목의 글", result.title to result.body)
    }

    @Test
    fun `글이 없거나 이모지 · 해시태그 · @태그뿐인 게시물은 글 없음 누락이고 링크만 저장한다`() {
        val captions = listOf(null, "🐰🐰", "#뉴진스 #하니 🐰", "#맛집#카페#성수", "#cafe@some.one 🐰", "@some.one ✨ 2026", " ")

        for (caption in captions) {
            val suffix = caption?.let { ": &quot;$it&quot;" }.orEmpty()
            web.enqueue(post("홍길동 on Instagram$suffix", "1 likes, 2 comments - gildong on May 12, 2026$suffix. "))
            val result = fetcher.fetch(localUrl("www.instagram.com/p/DXtnrWFEt1z/"))

            assertEquals(
                FetchMiss.POST_WITHOUT_TEXT to CollectLevel.LINK_MEMO,
                result.miss to result.collectLevel,
                caption,
            )
            assertEquals(listOf(null, null, null), listOf(result.title, result.body, result.ogImageUrl), caption)
        }
    }

    @Test
    fun `읽지 못한 게시물은 예외 없이 읽지 못함 누락이고 링크만 저장하며 무엇을 받았는지 상세로 돌려준다`() {
        val movedAway = "게시물이 아닌 곳으로 넘겼다"
        val cases = listOf(
            Triple(
                "미리보기 값이 없는 200",
                html(200, "<html><head><title>Instagram</title></head></html>"),
                "미리보기 값이 없다: status=200",
            ),
            Triple("400", html(400, ""), "status=400"),
            Triple("401", html(401, ""), "status=401"),
            Triple("403", html(403, ""), "status=403"),
            Triple("404", html(404, ""), "status=404"),
            Triple("410", html(410, ""), "status=410"),
            Triple("429", html(429, ""), "status=429"),
            Triple(
                "HTML 이 아님",
                MockResponse.Builder().code(200).setHeader("Content-Type", "application/json").body("{}").build(),
                "HTML 이 아닌 응답이 왔다",
            ),
            Triple(
                "로그인 화면으로 넘김",
                redirect(localUrl("www.instagram.com/accounts/login/?next=/p/DXtnrWFEt1z/")),
                "로그인 화면으로 넘겼다",
            ),
            Triple("상대 주소로 로그인 화면에 넘김", redirect("/accounts/login/"), "로그인 화면으로 넘겼다"),
            Triple("다른 사이트로 넘김", redirect(localUrl("www.facebook.com/accounts/login/")), movedAway),
            Triple("첫 화면으로 넘김", redirect(localUrl("www.instagram.com/")), movedAway),
            Triple("읽을 수 없는 주소로 넘김", redirect("http://[::1/post"), movedAway),
        )

        for ((name, response, detail) in cases) {
            val before = pages.pageRequests
            web.enqueue(response)
            val result = fetcher.fetch(localUrl("www.instagram.com/p/DXtnrWFEt1z/"))

            assertEquals(FetchMiss.POST_UNREADABLE to CollectLevel.LINK_MEMO, result.miss to result.collectLevel, name)
            assertEquals(detail, result.missDetail, name)
            assertNull(result.title, name)
            assertEquals(1, pages.pageRequests - before, name)
        }
    }

    @Test
    fun `게시물이 자기 주소로 다시 넘기면 되풀이하지 않고 읽지 못함으로 끝낸다`() {
        web.enqueue(redirect(localUrl("www.instagram.com/gildong/p/DXtnrWFEt1z/")))
        web.enqueue(post(title = POST_TITLE, description = POST_DESCRIPTION))

        val result = fetcher.fetch(localUrl("www.instagram.com/p/DXtnrWFEt1z/"))

        assertEquals(FetchMiss.POST_UNREADABLE to "게시물끼리 되풀이해 넘겼다", result.miss to result.missDetail)
        assertEquals(1, pages.pageRequests)
    }

    @Test
    fun `인스타그램의 서버 오류는 다시 시도할 수 있게 예외로 던진다`() {
        web.enqueue(html(503, ""))

        val error = assertFailsWith<AppException> { fetcher.fetch(localUrl("www.instagram.com/p/DXtnrWFEt1z/")) }

        assertEquals(LinkError.LINK_UNAVAILABLE, error.errorCode)
    }

    @Test
    fun `게시물의 호스트가 내부 주소로 해석되면 연결하지 않는다`() {
        dns.register("www.instagram.com", InetAddress.getByName("10.0.0.1"))

        val result = fetcher.fetch(localUrl("www.instagram.com/p/DXtnrWFEt1z/"))

        assertEquals(FetchMiss.UNSAFE_ADDRESS, result.miss)
    }

    @Test
    fun `대표 이미지는 robots_txt 를 확인하지 않고 내려받는다`() {
        val bytes = byteArrayOf(1, 2, 3)
        web.enqueue(image(bytes))

        val result = fetcher.fetchPostImage(localUrl("scontent.cdninstagram.com/v/1.jpg?a=1&b=2"))

        assertContentEquals(bytes, result)
        assertEquals("/v/1.jpg?a=1&b=2", assertNotNull(web.takeRequest(1, TimeUnit.SECONDS)).target)
        assertEquals(0, pages.robotsRequests)
    }

    @Test
    fun `인스타그램 이미지 서버가 아닌 주소의 이미지는 요청하지 않는다`() {
        val urls = listOf(
            localUrl("img.example.com/1.jpg"),
            localUrl("cdninstagram.com.evil.example/1.jpg"),
            "ftp://scontent.cdninstagram.com/1.jpg",
            "http://user:pw@scontent.cdninstagram.com:${web.port}/1.jpg",
            "주소가 아님",
        )

        for (url in urls) assertNull(fetcher.fetchPostImage(url), url)
        assertEquals(0, web.requestCount)
    }

    @Test
    fun `다른 주소로 넘기거나 너무 큰 이미지는 받지 않는다`() {
        val url = localUrl("scontent.cdninstagram.com/v/1.jpg")

        web.enqueue(redirect(localUrl("scontent.cdninstagram.com/v/2.jpg")))
        assertNull(fetcher.fetchPostImage(url))
        web.enqueue(image(ByteArray(10 * 1024 * 1024 + 1)))
        assertNull(fetcher.fetchPostImage(url))

        assertEquals(2, pages.pageRequests)
    }

    @Test
    fun `이미지 서버의 오류 응답은 예외로 던진다`() {
        web.enqueue(html(403, ""))

        val error =
            assertFailsWith<AppException> { fetcher.fetchPostImage(localUrl("scontent.cdninstagram.com/v/1.jpg")) }

        assertEquals(LinkError.LINK_BLOCKED, error.errorCode)
    }

    @Test
    fun `이미지 서버가 내부 주소로 해석되면 연결하지 않고 받지 않은 것으로 본다`() {
        dns.register("scontent.cdninstagram.com", InetAddress.getByName("10.0.0.1"))

        assertNull(fetcher.fetchPostImage(localUrl("scontent.cdninstagram.com/v/1.jpg")))
    }

    private fun post(title: String, description: String?): MockResponse = html(
        200,
        """<html><head><title>Instagram</title><meta property="og:title" content="$title" />""" +
            description?.let { """<meta property="og:description" content="$it" />""" }.orEmpty() +
            """<meta property="og:image" content="https://scontent.cdninstagram.com/v/1.jpg?a=1&amp;b=2" />""" +
            "</head><body><script>1</script></body></html>",
    )

    private fun html(code: Int, body: String): MockResponse = MockResponse.Builder()
        .code(code)
        .setHeader("Content-Type", "text/html; charset=utf-8")
        .body(body)
        .build()

    private fun redirect(location: String): MockResponse =
        MockResponse.Builder().code(302).addHeader("Location", location).build()

    private fun image(bytes: ByteArray): MockResponse = MockResponse.Builder()
        .code(200)
        .setHeader("Content-Type", "image/jpeg")
        .body(Buffer().write(bytes))
        .build()

    private fun localUrl(hostAndPath: String): String =
        "http://${hostAndPath.substringBefore('/')}:${web.port}/${hostAndPath.substringAfter('/', "")}"

    private companion object {
        const val POST_TITLE =
            "홍길동 (GILDONG) on Instagram: &quot;성수동 카페 다녀왔어요\n라떼가 &quot;진짜&quot; 맛있음&quot;"
        const val POST_DESCRIPTION =
            "1,234 likes, 56 comments - gildong.h on May 12, 2026: " +
                "&quot;성수동 카페 다녀왔어요\n라떼가 &quot;진짜&quot; 맛있음&quot;. "
    }
}
