package com.depromeet.checkout.infra.external.link

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.item.CollectLevel
import com.depromeet.checkout.core.item.FetchMiss
import com.depromeet.checkout.core.item.LinkError
import com.depromeet.checkout.core.item.Platform
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okio.Buffer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.net.Inet6Address
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.charset.Charset
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit
import java.util.zip.DeflaterOutputStream
import java.util.zip.GZIPOutputStream
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val MEGABYTE = 1024 * 1024

/** 남은 본문을 받지 않았다면 이 시간 안에 끝난다. 큰 본문을 끝까지 받으면 3초가 넘게 걸린다. */
private val QUICK: Duration = Duration.ofMillis(1_500)

class HttpLinkContentFetcherTest {
    private val youtube = MockWebServer()
    private val web = MockWebServer()
    private val pages = RobotsTxtDispatcher()
    private val clock = FixedClock(Instant.parse("2026-11-23T00:00:00Z"))
    private lateinit var fetcher: HttpLinkContentFetcher

    @BeforeEach
    fun setUp() {
        youtube.start()
        web.dispatcher = pages
        web.start()
        fetcher = HttpLinkContentFetcher(
            LinkFetchProperties(youtubeOembedUrl = youtube.url("/oembed").toString(), userAgent = TEST_USER_AGENT),
            dnsResolver = FakeDnsResolver(),
            localServerPorts = setOf(web.port),
            clock = clock,
        )
    }

    @AfterEach
    fun tearDown() {
        youtube.close()
        web.close()
    }

    @Test
    fun `유튜브 영상 주소면 oEmbed로 받은 제목·채널·썸네일을 돌려준다`() {
        youtube.enqueue(json(200, OEMBED_BODY))

        val result = fetcher.fetch("https://www.youtube.com/watch?v=abc123def45")

        assertEquals(Platform.YOUTUBE, result.platform)
        assertEquals(CollectLevel.AUTO, result.collectLevel)
        assertEquals("영상 제목", result.title)
        assertEquals("채널 이름", result.author)
        assertEquals("https://i.ytimg.com/vi/abc123def45/hqdefault.jpg", result.ogImageUrl)
    }

    @Test
    fun `oEmbed 요청에도 봇 이름을 User-Agent로 싣는다`() {
        youtube.enqueue(json(200, OEMBED_BODY))

        fetcher.fetch("https://www.youtube.com/watch?v=abc123def45")

        assertEquals(TEST_USER_AGENT, assertNotNull(youtube.takeRequest(1, TimeUnit.SECONDS)).headers["User-Agent"])
    }

    @Test
    fun `유튜브 주소 형태가 달라도 같은 영상으로 oEmbed에 요청한다`() {
        val urls = listOf(
            "https://www.youtube.com/watch?v=abc123def45",
            "https://youtu.be/abc123def45?si=share",
            "https://www.youtube.com/shorts/abc123def45",
            "https://www.youtube.com/live/abc123def45",
            "https://www.youtube.com/embed/abc123def45",
            "https://m.youtube.com/watch?v=abc123def45&t=30",
            "https://youtube.com/watch?v=abc123def45",
            "https://music.youtube.com/watch?v=abc123def45",
            "https://WWW.YouTube.com/watch?v=abc123def45",
            "https://www.youtube-nocookie.com/embed/abc123def45",
            "https://www.youtube.com/v/abc123def45",
            "http://www.youtube.com/v/abc123def45&hl=en_US&fs=1",
        )

        for (url in urls) {
            youtube.enqueue(json(200, OEMBED_BODY))
            fetcher.fetch(url)

            val requested = assertNotNull(youtube.takeRequest(1, TimeUnit.SECONDS), url).url
            assertEquals("https://www.youtube.com/watch?v=abc123def45", requested.queryParameter("url"), url)
            assertEquals("json", requested.queryParameter("format"), url)
        }
    }

    @Test
    fun `유튜브인데 영상 주소가 아니면 요청하지 않고 '요청 안 함' 누락을 돌려준다`() {
        val urls = listOf(
            "https://www.youtube.com/@channel",
            "https://www.youtube.com/playlist?list=PLabc",
            "https://www.youtube.com/watch",
            "https://www.youtube.com/watch?v=",
            "https://www.youtube.com/watch?v=short",
            "https://www.youtube.com/embed/videoseries?list=PLabc",
            "https://www.youtube.com/embed/live_stream?channel=UCabc",
        )

        for (url in urls) {
            val result = fetcher.fetch(url)

            assertEquals(Platform.YOUTUBE, result.platform, url)
            assertEquals(CollectLevel.LINK_MEMO, result.collectLevel, url)
            assertEquals(url, result.finalUrl, url)
            assertEquals(FetchMiss.NOT_REQUESTED, result.miss, url)
        }
        assertEquals(0, youtube.requestCount)
    }

    @Test
    fun `유튜브 oEmbed 오류 응답도 웹 페이지와 같은 예외로 바꾼다`() {
        val expected = mapOf(
            404 to LinkError.LINK_NOT_FOUND,
            401 to LinkError.LINK_BLOCKED,
            403 to LinkError.LINK_BLOCKED,
            429 to LinkError.LINK_RATE_LIMITED,
            500 to LinkError.LINK_UNAVAILABLE,
        )

        for ((code, error) in expected) {
            youtube.enqueue(json(code, "{}"))

            val thrown = assertFailsWith<AppException>("$code") { fetcher.fetch("https://youtu.be/abc123def45") }

            assertEquals(error, thrown.errorCode, "$code")
        }
    }

    @Test
    fun `유튜브 oEmbed가 제때 응답하지 않으면 '받을 수 없음' 예외를 던진다`() {
        val quickFetcher = HttpLinkContentFetcher(
            LinkFetchProperties(
                youtubeOembedUrl = youtube.url("/oembed").toString(),
                readTimeout = Duration.ofMillis(200),
            ),
            dnsResolver = FakeDnsResolver(),
        )
        youtube.enqueue(json(200, OEMBED_BODY).newBuilder().headersDelay(2, TimeUnit.SECONDS).build())

        val thrown = assertFailsWith<AppException> { quickFetcher.fetch("https://youtu.be/abc123def45") }

        assertEquals(LinkError.LINK_UNAVAILABLE, thrown.errorCode)
    }

    @Test
    fun `요청하지 않는 곳은 '요청 안 함' 누락과 최종 주소를 돌려준다`() {
        val url = "https://www.musinsa.com/products/1234567"

        val result = fetcher.fetch(url)

        assertEquals(Platform.OTHER, result.platform)
        assertEquals(CollectLevel.LINK_MEMO, result.collectLevel)
        assertEquals(url, result.finalUrl)
        assertEquals(FetchMiss.NOT_REQUESTED, result.miss)
        assertEquals("무신사", result.title)
    }

    @Test
    fun `요청하지 않는 곳은 대소문자·끝의 점·하위 도메인이 달라도 요청하지 않는다`() {
        val urls = listOf(
            "http://WWW.MUSINSA.COM:${web.port}/products/1234567",
            "http://www.musinsa.com.:${web.port}/products/1234567",
            "http://musinsa.com:${web.port}/products/1234567",
            "http://m.musinsa.com:${web.port}/products/1234567",
        )
        repeat(urls.size) { web.enqueue(html(200, ARTICLE_HTML)) }

        for (url in urls) {
            assertEquals(FetchMiss.NOT_REQUESTED, fetcher.fetch(url).miss, url)
        }
        assertEquals(0, web.requestCount)
    }

    @Test
    fun `SNS·쇼핑몰·지도·네이버 뉴스는 요청하지 않는다`() {
        val paths = listOf(
            "www.instagram.com/p/abc",
            "x.com/someone/status/1",
            "twitter.com/someone/status/1",
            "www.pinterest.com/pin/1",
            "kr.pinterest.com/pin/1",
            "www.pinterest.co.kr/pin/1",
            "www.facebook.com/someone/posts/1",
            "m.facebook.com/story.php?id=1",
            "www.threads.net/@someone/post/1",
            "www.threads.com/@someone/post/1",
            "www.tiktok.com/@someone/video/1",
            "place.map.kakao.com/1",
            "map.kakao.com/?itemId=1",
            "gift.kakao.com/product/1",
            "www.coupang.com/vp/products/1",
            "smartstore.naver.com/store/products/1",
            "www.musinsa.com/products/1",
            "www.29cm.co.kr/products/1",
            "ohou.se/productions/1",
            "n.news.naver.com/article/001/0000000001",
            "map.naver.com/p/entry/place/1",
        )
        repeat(paths.size) { web.enqueue(html(200, ARTICLE_HTML)) }

        for (path in paths) {
            val result = fetcher.fetch(localUrl(path))

            assertEquals(FetchMiss.NOT_REQUESTED, result.miss, path)
        }
        assertEquals(0, web.requestCount)
    }

    @Test
    fun `클로드 아티팩트·대화 공유 링크는 요청하지 않는다`() {
        // PRD 가져오기 '지원하지 않는 링크의 범위'(12/2 논의)에 클로드 아티팩트가 있다.
        val paths = listOf(
            "claude.ai/public/artifacts/0123abcd",
            "claude.ai/share/0123abcd",
            "0123abcd.claude.site/",
        )
        repeat(paths.size) { web.enqueue(html(200, ARTICLE_HTML)) }

        for (path in paths) {
            assertEquals(FetchMiss.NOT_REQUESTED, fetcher.fetch(localUrl(path)).miss, path)
        }
        assertEquals(0, web.requestCount)
    }

    @Test
    fun `웹 페이지면 og 태그의 제목·설명·대표 이미지와 본문을 돌려준다`() {
        web.enqueue(html(200, ARTICLE_HTML))
        val url = web.url("/post/1").toString()

        val result = fetcher.fetch(url)

        assertEquals(Platform.OTHER, result.platform)
        assertEquals(CollectLevel.AUTO, result.collectLevel)
        assertEquals(url, result.finalUrl)
        assertEquals("글 제목", result.title)
        assertEquals("글 설명", result.description)
        assertEquals("https://img.example.com/cover.jpg", result.ogImageUrl)
        assertEquals("첫 문단입니다. 둘째 문단입니다.", result.body)
        assertNull(result.miss)
    }

    @Test
    fun `블로그 호스트의 글이면 플랫폼은 BLOG다`() {
        val paths = listOf(
            "blog.naver.com/someone/223000000000",
            "m.blog.naver.com/someone/223000000000",
            "someone.tistory.com/12",
            "velog.io/@someone/post-1",
            "brunch.co.kr/@someone/3",
            "medium.com/@someone/post-1",
        )

        for (path in paths) {
            web.enqueue(html(200, ARTICLE_HTML))
            val result = fetcher.fetch(localUrl(path))

            assertEquals(Platform.BLOG, result.platform, path)
            assertEquals(CollectLevel.AUTO, result.collectLevel, path)
        }
    }

    @Test
    fun `목록에 없는 호스트라도 JSON-LD 최상위 타입이 블로그 글이나 블로그면 플랫폼은 BLOG다`() {
        val jsonLds = listOf(
            """{"@context":"https://schema.org","@type":["Article","BlogPosting"]}""",
            """{"@context":"https://schema.org","@type":"Blog"}""",
            """{"@type":"http://schema.org/BlogPosting"}""",
            """{"@context":"https://schema.org","@graph":[{"@type":"WebPage"},{"@type":"BlogPosting"}]}""",
            """{"@context":"https://schema.org","@graph":{"@type":"BlogPosting"}}""",
        )

        for (jsonLd in jsonLds) {
            web.enqueue(html(200, pageWithJsonLd(jsonLd)))
            val result = fetcher.fetch("http://myblog.example:${web.port}/2026/11/post")

            assertEquals(Platform.BLOG, result.platform, jsonLd)
        }
    }

    @Test
    fun `엄격한 JSON이 아닌 JSON-LD도 타입을 읽는다`() {
        val jsonLds = listOf(
            "{\"@type\":\"BlogPosting\",\"description\":\"첫 줄\n둘째 줄\"}",
            """{"@type":"BlogPosting","headline":"제목",}""",
            """/* <![CDATA[ */ {"@type":"BlogPosting"} /* ]]> */""",
            """<!-- {"@type":"BlogPosting"} -->""",
            """{"@type":"BlogPosting"};""",
        )

        for (jsonLd in jsonLds) {
            web.enqueue(html(200, pageWithJsonLd(jsonLd)))
            val result = fetcher.fetch("http://myblog.example:${web.port}/2026/11/post")

            assertEquals(Platform.BLOG, result.platform, jsonLd)
        }
    }

    @Test
    fun `RSS·og 타입이나 안쪽 객체의 Blog 타입만 있으면 플랫폼은 OTHER다`() {
        web.enqueue(
            html(
                200,
                """
                <html><head>
                  <meta property="og:type" content="article">
                  <link rel="alternate" type="application/rss+xml" href="/rss">
                  <script type="application/ld+json">{"@type":"NewsArticle","author":{"@type":"Blog","name":"칼럼"}}</script>
                </head><body><p>기사</p></body></html>
                """.trimIndent(),
            ),
        )

        val result = fetcher.fetch("http://news.example:${web.port}/article/1")

        assertEquals(Platform.OTHER, result.platform)
    }

    @Test
    fun `노션 호스트의 페이지면 플랫폼은 NOTION이다`() {
        val paths = listOf(
            "someone.notion.site/Page-Title-0123456789abcdef0123456789abcdef",
            "notion.so/someone/Page-Title-0123456789abcdef0123456789abcdef",
            "www.notion.so/Page-Title-0123456789abcdef0123456789abcdef",
            "app.notion.com/p/Page-Title-0123456789abcdef0123456789abcdef",
        )

        for (path in paths) {
            web.enqueue(html(200, ARTICLE_HTML))
            val result = fetcher.fetch(localUrl(path))

            assertEquals(Platform.NOTION, result.platform, path)
            assertEquals(CollectLevel.AUTO, result.collectLevel, path)
        }
    }

    @Test
    fun `노션 페이지가 404면 비공개로 보고 주소의 제목 조각과 '막힘' 누락을 돌려준다`() {
        web.enqueue(MockResponse.Builder().code(404).body("Not Found").build())
        val url = "http://www.notion.so:${web.port}/someone/" +
            "%EC%97%AC%ED%96%89-%EA%B3%84%ED%9A%8D-0123456789abcdef0123456789abcdef"

        val result = fetcher.fetch(url)

        assertEquals(Platform.NOTION, result.platform)
        assertEquals(CollectLevel.AUTO, result.collectLevel)
        assertEquals(url, result.finalUrl)
        assertEquals("여행 계획", result.title)
        assertEquals(FetchMiss.BLOCKED, result.miss)
    }

    @Test
    fun `네이버 블로그 글은 모바일 주소로 받고 그 주소를 최종 주소로 돌려준다`() {
        val mobileUrl = "http://m.blog.naver.com:${web.port}/someone/223000000000"
        val urls = listOf(
            "http://blog.naver.com:${web.port}/someone/223000000000",
            "http://blog.naver.com:${web.port}/PostView.naver?blogId=someone&logNo=223000000000",
            "http://blog.naver.com:${web.port}/PostView.nhn?blogId=someone&logNo=223000000000",
            "http://blog.naver.com:${web.port}/someone?Redirect=Log&logNo=223000000000",
            "http://blog.naver.com:${web.port}/PostList.nhn?blogId=someone&logNo=223000000000&categoryNo=0",
            mobileUrl,
        )

        for (url in urls) {
            web.enqueue(html(200, ARTICLE_HTML))
            val result = fetcher.fetch(url)

            val requested = assertNotNull(takePageRequest(), url).url
            assertEquals("m.blog.naver.com", requested.host, url)
            assertEquals("/someone/223000000000", requested.encodedPath, url)
            assertEquals(mobileUrl, result.finalUrl, url)
        }
    }

    @Test
    fun `네이버 블로그 글 주소가 아니면 모바일 주소로 바꾸지 않는다`() {
        // 최종 주소는 요청한 주소다. ASCII 밖의 글자(전각 숫자)는 퍼센트 인코딩해 요청하므로 인코딩된 형태가 된다.
        val paths = listOf(
            "section.blog.naver.com/ThemePost/123" to "section.blog.naver.com/ThemePost/123",
            "blog.naver.com/someone/category" to "blog.naver.com/someone/category",
            "blog.naver.com/Other.naver?blogId=someone&logNo=223000000000" to
                "blog.naver.com/Other.naver?blogId=someone&logNo=223000000000",
            "blog.naver.com/someone?logNo=223000000000" to "blog.naver.com/someone?logNo=223000000000",
            "blog.naver.com/PostView.naver?blogId=a/b&logNo=223000000000" to
                "blog.naver.com/PostView.naver?blogId=a/b&logNo=223000000000",
            "blog.naver.com/someone/２２３" to "blog.naver.com/someone/%EF%BC%92%EF%BC%92%EF%BC%93",
        )

        for ((path, requestedPath) in paths) {
            web.enqueue(html(200, ARTICLE_HTML))
            val result = fetcher.fetch(localUrl(path))

            val requested = assertNotNull(takePageRequest(), path).url
            assertEquals(path.substringBefore('/'), requested.host, path)
            assertEquals(localUrl(requestedPath), result.finalUrl, path)
        }
    }

    @Test
    fun `og 태그가 없으면 title·meta description·meta author를 쓴다`() {
        web.enqueue(html(200, PLAIN_HTML))

        val result = fetcher.fetch(web.url("/post/2").toString())

        assertEquals("문서 제목", result.title)
        assertEquals("메타 설명", result.description)
        assertEquals("작성자 이름", result.author)
        assertNull(result.ogImageUrl)
    }

    @Test
    fun `본문에서 메뉴·머리말·꼬리말·스크립트·폼은 뺀다`() {
        web.enqueue(html(200, NOISY_HTML))

        val result = fetcher.fetch(web.url("/post/3").toString())

        assertEquals("본문 문단입니다.", result.body)
    }

    @Test
    fun `응답 헤더에 문자 인코딩이 없으면 페이지의 meta charset으로 읽는다`() {
        web.enqueue(
            MockResponse.Builder()
                .code(200)
                .addHeader("Content-Type", "text/html")
                .body("""<html><head><meta charset="utf-8"><title>한글 제목</title></head><body></body></html>""")
                .build(),
        )

        val result = fetcher.fetch(web.url("/post/4").toString())

        assertEquals("한글 제목", result.title)
    }

    @Test
    fun `응답 헤더에 문자 인코딩이 있으면 그것으로 읽는다`() {
        val html = "<html><head><title>한글 제목</title></head><body></body></html>"
        web.enqueue(
            MockResponse.Builder()
                .code(200)
                .addHeader("Content-Type", "text/html;charset=EUC-KR")
                .body(Buffer().write(html.toByteArray(Charset.forName("EUC-KR"))))
                .build(),
        )

        val result = fetcher.fetch(web.url("/post/5").toString())

        assertEquals("한글 제목", result.title)
    }

    @Test
    fun `대표 이미지가 상대 경로면 페이지 주소 기준의 절대 주소로 돌려준다`() {
        web.enqueue(html(200, """<html><head><meta property="og:image" content="/img/cover.jpg"></head></html>"""))

        val result = fetcher.fetch(web.url("/post/6").toString())

        assertEquals(web.url("/img/cover.jpg").toString(), result.ogImageUrl)
    }

    @Test
    fun `응답 헤더의 문자 인코딩을 모르면 페이지의 meta charset으로 읽는다`() {
        web.enqueue(
            MockResponse.Builder()
                .code(200)
                .addHeader("Content-Type", "text/html; charset=utf8mb4")
                .body("""<html><head><meta charset="utf-8"><title>한글 제목</title></head><body></body></html>""")
                .build(),
        )

        val result = fetcher.fetch(web.url("/post/7").toString())

        assertEquals("한글 제목", result.title)
    }

    @Test
    fun `본문 글자가 없으면 본문은 null이다`() {
        web.enqueue(html(200, "<html><head><title>제목</title></head><body><nav>메뉴</nav></body></html>"))

        val result = fetcher.fetch(web.url("/post/8").toString())

        assertNull(result.body)
    }

    @Test
    fun `제목은 500자까지만 돌려준다`() {
        val title = "가".repeat(500)
        web.enqueue(html(200, """<html><head><meta property="og:title" content="${title}나다"></head></html>"""))
        youtube.enqueue(json(200, """{"title": "${title}나다"}"""))

        val page = fetcher.fetch(web.url("/post/9").toString())
        val video = fetcher.fetch("https://youtu.be/abc123def45")

        assertEquals(title, page.title)
        assertEquals(title, video.title)
    }

    @Test
    fun `설명은 2,000자까지만 돌려준다`() {
        val description = "가".repeat(2_000)
        web.enqueue(
            html(200, """<html><head><meta property="og:description" content="${description}나다"></head></html>"""),
        )

        val result = fetcher.fetch(web.url("/post/10").toString())

        assertEquals(description, result.description)
    }

    @Test
    fun `본문은 6,000자까지만 돌려준다`() {
        val body = "가".repeat(6_000)
        web.enqueue(html(200, "<html><body><p>${body}나다</p></body></html>"))

        val result = fetcher.fetch(web.url("/post/11").toString())

        assertEquals(body, result.body)
    }

    @Test
    fun `대표 이미지 주소가 2,048자를 넘거나 http·https가 아니면 버린다`() {
        val path = "/" + "a".repeat(2_048)
        val images = listOf(
            web.url(path).toString(),
            "data:image/png;base64,iVBORw0KGgo",
            "ftp://cdn.example/cover.jpg",
        )
        for (image in images) {
            web.enqueue(
                html(200, """<html><head><meta property="og:image" content="$image"></head></html>"""),
            )
        }
        youtube.enqueue(json(200, """{"title": "영상", "thumbnail_url": "javascript:alert(1)"}"""))

        for (image in images) {
            assertNull(fetcher.fetch(web.url("/post/12").toString()).ogImageUrl, image)
        }
        assertNull(fetcher.fetch("https://youtu.be/abc123def45").ogImageUrl)
    }

    @Test
    fun `웹 페이지는 앞 3MB까지만 읽고 그 뒤는 보지 않는다`() {
        val head = """<html><head><title>글 제목</title><script>"""
        val padding = "a".repeat(3 * 1024 * 1024 - head.length)
        val afterLimit = """</script><meta property="og:image" content="https://cdn.example/cover.jpg"></head></html>"""
        web.enqueue(html(200, head + padding + afterLimit))

        val result = fetcher.fetch(web.url("/post/13").toString())

        assertEquals("글 제목", result.title)
        assertNull(result.ogImageUrl)
    }

    @Test
    fun `HTML이 아니거나 3MB를 넘는 응답은 남은 본문을 받지 않고 끝낸다`() {
        // 1MB씩 0.5초 간격으로 보낸다. 끝까지 받으면 PDF는 4초, HTML은 3초가 넘게 걸린다.
        web.enqueue(
            MockResponse.Builder()
                .code(200)
                .addHeader("Content-Type", "application/pdf")
                .body("%PDF-".padEnd(8 * MEGABYTE, 'a'))
                .throttleBody(MEGABYTE.toLong(), 500, TimeUnit.MILLISECONDS)
                .build(),
        )
        web.enqueue(
            MockResponse.Builder()
                .code(200)
                .addHeader("Content-Type", "text/html;charset=UTF-8")
                .body("<html><head><title>글 제목</title></head><body>".padEnd(9 * MEGABYTE, 'a'))
                .throttleBody(3L * MEGABYTE, 500, TimeUnit.MILLISECONDS)
                .build(),
        )

        val notHtml = timed { fetcher.fetch(web.url("/files/big.pdf").toString()) }
        val page = timed { fetcher.fetch(web.url("/post/big").toString()) }

        assertEquals(FetchMiss.NOT_HTML, notHtml.first.miss)
        assertTrue(notHtml.second < Duration.ofSeconds(2), "PDF ${notHtml.second}")
        assertEquals("글 제목", page.first.title)
        assertTrue(page.second < Duration.ofMillis(1_500), "HTML ${page.second}")
    }

    @Test
    fun `압축한 PDF 는 남은 본문을 받지 않고 HTML 아님 누락으로 끝난다`() {
        web.enqueue(slowGzipped("application/pdf", "%PDF-"))

        val (result, elapsed) = timed { fetcher.fetch(web.url("/files/big.pdf").toString()) }

        assertEquals(FetchMiss.NOT_HTML, result.miss)
        assertTrue(elapsed < QUICK, "PDF $elapsed")
    }

    @Test
    fun `압축한 큰 HTML 은 앞 3MB 만 읽고 남은 본문을 받지 않고 제목을 돌려준다`() {
        web.enqueue(slowGzipped("text/html;charset=UTF-8", "<html><head><title>글 제목</title></head><body>"))

        val (result, elapsed) = timed { fetcher.fetch(web.url("/post/big").toString()) }

        assertEquals("글 제목", result.title)
        assertTrue(elapsed < QUICK, "HTML $elapsed")
    }

    // 아래 오류·리다이렉트 테스트의 큰 본문은 끝까지 받으면 4초가 걸려 전체 시간 상한(1.5초)을 넘긴다.
    // 넘기면 상태 코드와 상관없이 '받을 수 없음'이 된다.

    @Test
    fun `본문이 큰 404 는 끝까지 받지 않고 LINK_NOT_FOUND 로 끝난다`() {
        val limited = limitedFetcher()
        web.enqueue(slowBody(404))

        val (error, elapsed) = timed { assertFailsWith<AppException> { limited.fetch(web.url("/gone").toString()) } }

        assertEquals(LinkError.LINK_NOT_FOUND, error.errorCode)
        assertTrue(elapsed < QUICK, "404 $elapsed")
    }

    @Test
    fun `본문이 큰 403 은 끝까지 받지 않고 LINK_BLOCKED 로 끝난다`() {
        val limited = limitedFetcher()
        web.enqueue(slowBody(403))

        val (error, elapsed) = timed { assertFailsWith<AppException> { limited.fetch(web.url("/blocked").toString()) } }

        assertEquals(LinkError.LINK_BLOCKED, error.errorCode)
        assertTrue(elapsed < QUICK, "403 $elapsed")
    }

    @Test
    fun `본문이 큰 429 는 끝까지 받지 않고 LINK_RATE_LIMITED 로 끝난다`() {
        val limited = limitedFetcher()
        web.enqueue(slowBody(429))

        val (error, elapsed) = timed { assertFailsWith<AppException> { limited.fetch(web.url("/busy").toString()) } }

        assertEquals(LinkError.LINK_RATE_LIMITED, error.errorCode)
        assertTrue(elapsed < QUICK, "429 $elapsed")
    }

    @Test
    fun `본문이 큰 노션 404 는 끝까지 받지 않고 비공개 누락으로 끝난다`() {
        val limited = limitedFetcher()
        val notionUrl = "http://www.notion.so:${web.port}/someone/Page-Title-0123456789abcdef0123456789abcdef"
        web.enqueue(slowBody(404))

        val (result, elapsed) = timed { limited.fetch(notionUrl) }

        assertEquals(FetchMiss.BLOCKED, result.miss)
        assertTrue(elapsed < QUICK, "notion 404 $elapsed")
    }

    @Test
    fun `본문이 큰 리다이렉트는 끝까지 받지 않고 옮긴 페이지의 제목을 돌려준다`() {
        val limited = limitedFetcher()
        web.enqueue(slowBody(301).newBuilder().addHeader("Location", "/moved").build())
        web.enqueue(html(200, ARTICLE_HTML))

        val (result, elapsed) = timed { limited.fetch(web.url("/old").toString()) }

        assertEquals("글 제목", result.title)
        assertTrue(elapsed < QUICK, "redirect $elapsed")
    }

    @Test
    fun `본문이 큰 304 는 끝까지 받지 않고 LINK_UNAVAILABLE 로 끝난다`() {
        val limited = limitedFetcher()
        web.enqueue(slowBody(304))

        val (error, elapsed) = timed { assertFailsWith<AppException> { limited.fetch(web.url("/cached").toString()) } }

        assertEquals(LinkError.LINK_UNAVAILABLE, error.errorCode)
        assertTrue(elapsed < QUICK, "304 $elapsed")
    }

    @Test
    fun `본문이 큰 robots_txt 404 는 끝까지 받지 않고 모두 허용으로 보고 페이지를 받는다`() {
        val limited = limitedFetcher()
        pages.robotsByHost["notfound.example"] = slowBody(404)
        web.enqueue(html(200, ARTICLE_HTML))

        val (result, elapsed) = timed { limited.fetch(localUrl("notfound.example/post")) }

        assertEquals("글 제목", result.title)
        assertTrue(elapsed < QUICK, "404 $elapsed")
    }

    @Test
    fun `본문이 큰 robots_txt 429 는 끝까지 받지 않고 LINK_RATE_LIMITED 로 끝난다`() {
        val limited = limitedFetcher()
        pages.robotsByHost["busy.example"] = slowBody(429)

        val (error, elapsed) = timed { assertFailsWith<AppException> { limited.fetch(localUrl("busy.example/post")) } }

        assertEquals(LinkError.LINK_RATE_LIMITED, error.errorCode)
        assertEquals("robots.txt 를 받지 못했다: status=429", error.detail)
        assertTrue(elapsed < QUICK, "429 $elapsed")
    }

    @Test
    fun `본문이 큰 robots_txt 리다이렉트는 끝까지 받지 않고 옮긴 규칙을 적용한다`() {
        val limited = limitedFetcher()
        pages.robotsByHost["moved.example"] =
            slowBody(301).newBuilder().addHeader("Location", localUrl("rules.example/robots.txt")).build()
        pages.robotsByHost["rules.example"] = robotsTxt("User-agent: *\nDisallow: /post\n")

        val (result, elapsed) = timed { limited.fetch(localUrl("moved.example/post")) }

        assertEquals(FetchMiss.ROBOTS_DISALLOWED, result.miss)
        assertTrue(elapsed < QUICK, "redirect $elapsed")
    }

    @Test
    fun `500KiB 를 넘는 robots_txt 는 앞부분만 읽고 남은 본문을 받지 않고 규칙을 적용한다`() {
        val limited = limitedFetcher()
        pages.robotsByHost["big.example"] =
            robotsTxt("User-agent: *\nDisallow: /post\n# ".padEnd(8 * MEGABYTE, 'a'))
                .newBuilder().throttleBody(MEGABYTE.toLong(), 500, TimeUnit.MILLISECONDS).build()

        val (result, elapsed) = timed { limited.fetch(localUrl("big.example/post")) }

        assertEquals(FetchMiss.ROBOTS_DISALLOWED, result.miss)
        assertTrue(elapsed < QUICK, "big $elapsed")
    }

    @Test
    fun `gzip·deflate로 압축한 페이지를 풀어 읽는다`() {
        web.enqueue(gzipped(200, "text/html;charset=UTF-8", ARTICLE_HTML))
        web.enqueue(
            MockResponse.Builder()
                .code(200)
                .addHeader("Content-Type", "text/html;charset=UTF-8")
                .addHeader("Content-Encoding", "deflate")
                .body(Buffer().write(deflate(ARTICLE_HTML.toByteArray(Charsets.UTF_8))))
                .build(),
        )

        val gzip = fetcher.fetch(web.url("/gzip").toString())
        val deflate = fetcher.fetch(web.url("/deflate").toString())

        assertEquals("글 제목", gzip.title)
        assertEquals("글 제목", deflate.title)
        assertEquals("gzip, deflate", assertNotNull(takePageRequest()).headers["Accept-Encoding"])
    }

    @Test
    fun `압축했다고 밝혔지만 본문이 비어 있으면 빈 본문으로 읽는다`() {
        val emptyGzip = MockResponse.Builder()
            .code(200)
            .addHeader("Content-Type", "text/plain")
            .addHeader("Content-Encoding", "gzip")
            .build()
        pages.robotsByHost["myblog.example"] = emptyGzip
        web.enqueue(
            MockResponse.Builder()
                .code(200)
                .addHeader("Content-Type", "text/html;charset=UTF-8")
                .addHeader("Content-Encoding", "deflate")
                .build(),
        )

        val result = fetcher.fetch(localUrl("myblog.example/post"))

        assertNull(result.miss)
        assertNull(result.title)
        assertEquals(1, pages.pageRequests)
    }

    @Test
    fun `요청에 적지 않은 인코딩으로 압축한 응답은 '받을 수 없음' 예외를 던진다`() {
        web.enqueue(html(200, ARTICLE_HTML).newBuilder().addHeader("Content-Encoding", "br").build())

        val error = assertFailsWith<AppException> { fetcher.fetch(web.url("/brotli").toString()) }

        assertEquals(LinkError.LINK_UNAVAILABLE, error.errorCode)
    }

    @Test
    fun `압축한 웹 페이지도 푼 바이트로 앞 3MB까지만 읽는다`() {
        val head = """<html><head><title>글 제목</title><script>"""
        val padding = "a".repeat(3 * MEGABYTE - head.length)
        val afterLimit = """</script><meta property="og:image" content="https://cdn.example/cover.jpg"></head></html>"""
        web.enqueue(gzipped(200, "text/html;charset=UTF-8", head + padding + afterLimit))

        val result = fetcher.fetch(web.url("/post/13").toString())

        assertEquals("글 제목", result.title)
        assertNull(result.ogImageUrl)
    }

    /** 8MB 본문을 1MB씩 0.5초 간격으로 보내는 응답. 끝까지 받으면 4초가 걸린다. */
    private fun slowBody(code: Int): MockResponse = MockResponse.Builder()
        .code(code)
        .addHeader("Content-Type", "text/html;charset=UTF-8")
        .body("<html>".padEnd(8 * MEGABYTE, 'a'))
        .throttleBody(MEGABYTE.toLong(), 500, TimeUnit.MILLISECONDS)
        .build()

    /** 전체 시간 상한을 [totalTimeout] 으로 줄인 수집기. 큰 본문을 끝까지 받으면 상한에 걸려 '받을 수 없음'이 된다. */
    private fun limitedFetcher(totalTimeout: Duration = QUICK) = HttpLinkContentFetcher(
        LinkFetchProperties(userAgent = TEST_USER_AGENT, totalTimeout = totalTimeout),
        dnsResolver = FakeDnsResolver(),
        localServerPorts = setOf(web.port),
        clock = clock,
    )

    /** gzip 으로 압축한 본문과 `Content-Encoding: gzip` 을 단 응답. */
    private fun gzipped(code: Int, contentType: String, body: String): MockResponse {
        val compressed = Buffer()
        GZIPOutputStream(compressed.outputStream()).use { it.write(body.toByteArray(Charsets.UTF_8)) }
        return MockResponse.Builder()
            .code(code)
            .addHeader("Content-Type", contentType)
            .addHeader("Content-Encoding", "gzip")
            .body(compressed)
            .build()
    }

    /**
     * [prefix] 뒤를 채운 4MB 와 줄지 않는 8MB 를 gzip 으로 압축해 1MB씩 0.5초 간격으로 보내는 응답.
     * 앞부분은 잘 줄어드는 글자라 첫 1MB 안에 다 온다. 뒤는 줄지 않는 글자라 끝까지 받으면 압축된 채로 3초가 넘게 걸린다.
     */
    private fun slowGzipped(contentType: String, prefix: String): MockResponse =
        gzipped(200, contentType, prefix.padEnd(4 * MEGABYTE, 'a') + incompressibleText(8 * MEGABYTE))
            .newBuilder().throttleBody(MEGABYTE.toLong(), 500, TimeUnit.MILLISECONDS).build()

    /** zlib 머리를 붙인 deflate 압축. */
    private fun deflate(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        DeflaterOutputStream(out).use { it.write(bytes) }
        return out.toByteArray()
    }

    /** 압축해도 거의 줄지 않는 [length] 자 영숫자. */
    private fun incompressibleText(length: Int): String {
        val random = Random(214)
        val alphabet = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
        return String(CharArray(length) { alphabet[random.nextInt(alphabet.length)] })
    }

    private fun <T> timed(block: () -> T): Pair<T, Duration> {
        val started = System.nanoTime()
        val result = block()
        return result to Duration.ofNanos(System.nanoTime() - started)
    }

    @Test
    fun `응답 헤더 한 줄이 길어도 페이지를 받는다`() {
        // 노션은 보안 정책 헤더(Content-Security-Policy)를 한 줄 8,637~10,772바이트로 보낸다(12/2 수동 확인). 기본 상한은 8,192바이트다.
        web.enqueue(
            MockResponse.Builder()
                .code(200)
                .addHeader("Content-Type", "text/html;charset=UTF-8")
                .addHeader("Content-Security-Policy", "script-src " + "https://cdn.example ".repeat(1_000))
                .body("<html><head><title>노션 페이지</title></head><body>본문</body></html>")
                .build(),
        )

        val result = fetcher.fetch(web.url("/page").toString())

        assertEquals("노션 페이지", result.title)
    }

    @Test
    fun `HTML이 아닌 응답은 내용을 읽지 않고 'HTML 아님' 누락을 돌려준다`() {
        val contentTypes = listOf("application/pdf", "image/png", "text/plain;charset=UTF-8")
        for (contentType in contentTypes) {
            web.enqueue(
                MockResponse.Builder()
                    .code(200)
                    .addHeader("Content-Type", contentType)
                    .body("<html><head><title>제목</title></head><body>본문</body></html>")
                    .build(),
            )
        }

        for (contentType in contentTypes) {
            val result = fetcher.fetch(web.url("/files/report").toString())

            assertEquals(FetchMiss.NOT_HTML, result.miss, contentType)
            assertNull(result.title, contentType)
            assertNull(result.body, contentType)
            assertEquals(CollectLevel.AUTO, result.collectLevel, contentType)
        }
    }

    @Test
    fun `한 링크에 쓰는 전체 시간을 넘기면 '받을 수 없음' 예외를 던진다`() {
        // 0.1초마다 10바이트씩 보내 읽기 제한(10초)에는 걸리지 않지만 다 받는 데 3초가 걸린다.
        web.enqueue(
            MockResponse.Builder()
                .code(200)
                .addHeader("Content-Type", "text/html;charset=UTF-8")
                .body("<html><head><title>제목</title></head><body>${"가".repeat(100)}</body></html>")
                .throttleBody(10, 100, TimeUnit.MILLISECONDS)
                .build(),
        )
        val limited = HttpLinkContentFetcher(
            LinkFetchProperties(userAgent = TEST_USER_AGENT, totalTimeout = Duration.ofMillis(500)),
            dnsResolver = FakeDnsResolver(),
            localServerPorts = setOf(web.port),
            clock = clock,
        )

        val startedAt = System.nanoTime()
        val error = assertFailsWith<AppException> { limited.fetch(web.url("/slow").toString()) }
        val elapsed = Duration.ofNanos(System.nanoTime() - startedAt)

        assertEquals(LinkError.LINK_UNAVAILABLE, error.errorCode)
        assertEquals("cause=TimeoutException", error.detail)
        assertTrue(elapsed < Duration.ofSeconds(2), "전체 시간 상한에서 멈춰야 한다: $elapsed")
    }

    @Test
    fun `수집을 기다리던 스레드가 인터럽트되면 '받을 수 없음' 예외를 던지고 인터럽트 상태를 남긴다`() {
        // robots.txt 를 천천히 보내 수집이 끝나기 전에 기다리기 시작하게 한다.
        pages.robotsByHost["slow.example"] = slowBody(200)
        Thread.currentThread().interrupt()

        val error = try {
            assertFailsWith<AppException> { fetcher.fetch(localUrl("slow.example/post")) }
        } finally {
            assertTrue(Thread.interrupted(), "인터럽트 상태를 되살려야 한다")
        }

        assertEquals(LinkError.LINK_UNAVAILABLE, error.errorCode)
        assertEquals("cause=InterruptedException", error.detail)
    }

    @Test
    fun `meta author가 없으면 네이버 블로그·벨로그·티스토리 주소의 계정을 작성자로 쓴다`() {
        val authorsByUrl = mapOf(
            "http://blog.naver.com:${web.port}/someone/223000000000" to "someone",
            "http://velog.io:${web.port}/@writer/my-post" to "writer",
            "http://myblog.tistory.com:${web.port}/12" to "myblog",
            // 주소에서 뽑는 곳은 위 세 곳뿐이다.
            "http://brunch.co.kr:${web.port}/@writer/1" to null,
        )
        val page = "<html><head><title>제목</title></head><body>본문</body></html>"

        for ((url, author) in authorsByUrl) {
            web.enqueue(html(200, page))

            assertEquals(author, fetcher.fetch(url).author, url)
        }
    }

    @Test
    fun `meta author가 있으면 주소의 계정보다 그것을 작성자로 쓴다`() {
        web.enqueue(html(200, """<html><head><meta name="author" content="글쓴이"></head><body>본문</body></html>"""))

        val result = fetcher.fetch("http://velog.io:${web.port}/@writer/my-post")

        assertEquals("글쓴이", result.author)
    }

    @Test
    fun `응답에 Content-Type이 없거나 비었거나 XHTML이면 HTML로 읽는다`() {
        val page = "<html><head><title>제목</title></head><body>본문</body></html>"
        web.enqueue(MockResponse.Builder().code(200).body(page).build())
        web.enqueue(MockResponse.Builder().code(200).addHeader("Content-Type", "").body(page).build())
        web.enqueue(
            MockResponse.Builder().code(200).addHeader("Content-Type", "application/xhtml+xml").body(page).build(),
        )

        for (path in listOf("/post/14", "/post/15", "/post/16")) {
            val result = fetcher.fetch(web.url(path).toString())

            assertNull(result.miss, path)
            assertEquals("제목", result.title, path)
        }
    }

    @Test
    fun `웹 페이지가 404·410이면 '없는 링크' 예외를 던진다`() {
        for (code in listOf(404, 410)) {
            web.enqueue(html(code, "<html></html>"))

            val error = assertFailsWith<AppException>("$code") { fetcher.fetch(web.url("/gone/$code").toString()) }

            assertEquals(LinkError.LINK_NOT_FOUND, error.errorCode, "$code")
        }
    }

    @Test
    fun `웹 페이지가 401·403이나 그 밖의 4xx면 '막힌 링크' 예외를 던진다`() {
        for (code in listOf(401, 403, 400, 405, 451)) {
            web.enqueue(html(code, "<html></html>"))

            val error = assertFailsWith<AppException>("$code") { fetcher.fetch(web.url("/blocked/$code").toString()) }

            assertEquals(LinkError.LINK_BLOCKED, error.errorCode, "$code")
        }
    }

    @Test
    fun `웹 페이지가 429면 '호출 한도' 예외를 던진다`() {
        web.enqueue(html(429, "<html></html>"))

        val error = assertFailsWith<AppException> { fetcher.fetch(web.url("/busy").toString()) }

        assertEquals(LinkError.LINK_RATE_LIMITED, error.errorCode)
    }

    @Test
    fun `웹 페이지가 5xx면 '받을 수 없음' 예외를 던진다`() {
        for (code in listOf(500, 502, 503)) {
            web.enqueue(html(code, "<html></html>"))

            val error = assertFailsWith<AppException>("$code") { fetcher.fetch(web.url("/down/$code").toString()) }

            assertEquals(LinkError.LINK_UNAVAILABLE, error.errorCode, "$code")
        }
    }

    @Test
    fun `웹 페이지가 제때 응답하지 않거나 연결되지 않으면 '받을 수 없음' 예외를 던진다`() {
        val closedPort = ServerSocket(0).use { it.localPort }
        val quickFetcher = HttpLinkContentFetcher(
            LinkFetchProperties(
                youtubeOembedUrl = youtube.url("/oembed").toString(),
                readTimeout = Duration.ofMillis(200),
            ),
            dnsResolver = FakeDnsResolver(),
            localServerPorts = setOf(web.port, closedPort),
        )
        web.enqueue(html(200, ARTICLE_HTML).newBuilder().headersDelay(2, TimeUnit.SECONDS).build())

        val slow = assertFailsWith<AppException> { quickFetcher.fetch(web.url("/slow").toString()) }
        val refused = assertFailsWith<AppException> { quickFetcher.fetch("http://closed.example:$closedPort/post") }

        assertEquals(LinkError.LINK_UNAVAILABLE, slow.errorCode)
        assertEquals(LinkError.LINK_UNAVAILABLE, refused.errorCode)
        // 상세에는 Spring 이 감싼 예외가 아니라 원인 예외의 종류만 남긴다. 원인의 메시지에는 주소가 들어 있다.
        assertEquals("cause=SocketTimeoutException", slow.detail)
        assertEquals("cause=HttpHostConnectException", refused.detail)
    }

    @Test
    fun `웹 페이지의 도메인이 없으면 페이지를 요청하지 않고 '없는 링크' 예외를 던진다`() {
        val dns = FakeDnsResolver().apply { registerUnknown("nowhere.example") }
        val fetcher = fetcherWith(dns)

        val error = assertFailsWith<AppException> { fetcher.fetch(localUrl("nowhere.example/post")) }

        assertEquals(LinkError.LINK_NOT_FOUND, error.errorCode)
        assertEquals("cause=UnknownHostException", error.detail)
        assertEquals(0, pages.pageRequests)
    }

    @Test
    fun `넘어간 페이지의 도메인이 없으면 '없는 링크' 예외를 던진다`() {
        val dns = FakeDnsResolver().apply { registerUnknown("nowhere.example") }
        val fetcher = fetcherWith(dns)
        web.enqueue(redirect(localUrl("nowhere.example/post")))

        val error = assertFailsWith<AppException> { fetcher.fetch(localUrl("bit.ly/3abcXYZ")) }

        assertEquals(LinkError.LINK_NOT_FOUND, error.errorCode)
    }

    @Test
    fun `robots_txt가 없는 도메인으로 넘기면 따라가지 않고 robots_txt가 없는 것으로 본다`() {
        val dns = FakeDnsResolver().apply { registerUnknown("nowhere.example") }
        val fetcher = fetcherWith(dns)
        pages.robotsByHost["myblog.example"] = redirect(localUrl("nowhere.example/robots.txt"))
        web.enqueue(html(200, ARTICLE_HTML))

        val result = fetcher.fetch(localUrl("myblog.example/post"))

        assertNull(result.miss)
        assertEquals(1, pages.pageRequests)
    }

    @Test
    fun `oEmbed 호스트를 찾지 못하면 링크 탓이 아니라 '받을 수 없음' 예외를 던진다`() {
        // .invalid 는 해석되지 않도록 예약된 최상위 도메인이다 (RFC 6761).
        val fetcher = HttpLinkContentFetcher(
            LinkFetchProperties(youtubeOembedUrl = "http://oembed.invalid/oembed", userAgent = TEST_USER_AGENT),
            dnsResolver = FakeDnsResolver(),
            localServerPorts = setOf(web.port),
        )

        val error = assertFailsWith<AppException> { fetcher.fetch("https://www.youtube.com/watch?v=abc123def45") }

        assertEquals(LinkError.LINK_UNAVAILABLE, error.errorCode)
    }

    private fun fetcherWith(dns: FakeDnsResolver) = HttpLinkContentFetcher(
        LinkFetchProperties(youtubeOembedUrl = youtube.url("/oembed").toString(), userAgent = TEST_USER_AGENT),
        dnsResolver = dns,
        localServerPorts = setOf(web.port),
        clock = clock,
    )

    @Test
    fun `서버가 503과 Retry-After를 줘도 다시 요청하지 않는다`() {
        web.enqueue(MockResponse.Builder().code(503).addHeader("Retry-After", "1").build())
        web.enqueue(html(200, ARTICLE_HTML))

        runCatching { fetcher.fetch(web.url("/post/9").toString()) }

        assertEquals(1, pages.pageRequests)
    }

    @Test
    fun `앞선 응답이 준 쿠키를 다음 요청에 싣지 않는다`() {
        web.enqueue(html(200, ARTICLE_HTML).newBuilder().addHeader("Set-Cookie", "session=abc; Path=/").build())
        web.enqueue(html(200, ARTICLE_HTML))

        fetcher.fetch(web.url("/post/10").toString())
        assertNotNull(takePageRequest())

        fetcher.fetch(web.url("/post/11").toString())

        assertNull(assertNotNull(takePageRequest()).headers["Cookie"])
    }

    @Test
    fun `robots_txt와 페이지 요청에 봇 이름을 User-Agent로 싣는다`() {
        web.enqueue(html(200, ARTICLE_HTML))

        fetcher.fetch(localUrl("myblog.example/2026/11/post"))

        val robots = assertNotNull(web.takeRequest(1, TimeUnit.SECONDS))
        val page = assertNotNull(web.takeRequest(1, TimeUnit.SECONDS))
        assertEquals("/robots.txt", robots.url.encodedPath)
        assertEquals(TEST_USER_AGENT, robots.headers["User-Agent"])
        assertEquals(TEST_USER_AGENT, page.headers["User-Agent"])
    }

    @Test
    fun `robots_txt는 호스트마다 24시간 기억하고 그 뒤에 다시 받는다`() {
        repeat(3) { web.enqueue(html(200, ARTICLE_HTML)) }

        fetcher.fetch(localUrl("myblog.example/2026/11/a"))
        clock.advance(Duration.ofHours(23))
        fetcher.fetch(localUrl("myblog.example/2026/11/b"))
        val within24Hours = pages.robotsRequests
        clock.advance(Duration.ofHours(1))
        fetcher.fetch(localUrl("myblog.example/2026/11/c"))

        assertEquals(1, within24Hours)
        assertEquals(2, pages.robotsRequests)
    }

    @Test
    fun `robots_txt는 앞 500KiB까지만 읽고 그 뒤의 규칙은 따르지 않는다`() {
        // RFC 9309 는 500KiB 까지는 해석하라고 한다. 넘는 부분은 읽지 않으니 거기 적힌 금지 규칙도 모른다.
        val padding = "# ${"x".repeat(97)}\n".repeat(6_000)
        pages.robots = robotsTxt("User-agent: *\nDisallow: /early\n${padding}Disallow: /late\n")
        web.enqueue(html(200, ARTICLE_HTML))

        val early = fetcher.fetch(localUrl("myblog.example/early/post"))
        val late = fetcher.fetch(localUrl("myblog.example/late/post"))

        assertEquals(FetchMiss.ROBOTS_DISALLOWED, early.miss)
        assertNull(late.miss)
    }

    @Test
    fun `robots_txt가 CR로만 줄을 나눠도 500KiB 안의 규칙은 지킨다`() {
        // RFC 9309 는 CR, LF, CRLF 를 모두 줄바꿈으로 본다. 자를 때 LF 만 찾으면 CR 로만 나눈 파일은 통째로 버려진다.
        val padding = "# ${"x".repeat(97)}\r".repeat(6_000)
        pages.robots = robotsTxt("User-agent: *\rDisallow: /early\r${padding}Disallow: /late\r")
        // 규칙을 잃으면 두 주소 모두 페이지를 요청하므로 응답을 둘 넣어 둔다.
        repeat(2) { web.enqueue(html(200, ARTICLE_HTML)) }

        val early = fetcher.fetch(localUrl("myblog.example/early/post"))
        val late = fetcher.fetch(localUrl("myblog.example/late/post"))

        assertEquals(FetchMiss.ROBOTS_DISALLOWED, early.miss)
        assertNull(late.miss)
    }

    @Test
    fun `robots_txt에 우리 봇 이름의 허용 규칙이 있으면 별표의 금지 규칙보다 그것을 따른다`() {
        pages.robots = robotsTxt("User-agent: TestBot\nAllow: /\n\nUser-agent: *\nDisallow: /")
        web.enqueue(html(200, ARTICLE_HTML))

        val result = fetcher.fetch(localUrl("myblog.example/post"))

        assertNull(result.miss)
    }

    @Test
    fun `robots_txt가 우리 봇 이름을 막으면 별표가 허용해도 받지 않는다`() {
        pages.robots = robotsTxt("User-agent: TestBot\nDisallow: /\n\nUser-agent: *\nAllow: /")

        val result = fetcher.fetch(localUrl("myblog.example/post"))

        assertEquals(FetchMiss.ROBOTS_DISALLOWED, result.miss)
    }

    @Test
    fun `robots_txt가 5xx면 페이지를 요청하지 않고 '받을 수 없음' 예외를 던진다`() {
        for (code in listOf(500, 502, 503)) {
            pages.robots = MockResponse.Builder().code(code).build()

            val error = assertFailsWith<AppException>("$code") {
                fetcher.fetch(localUrl("myblog.example/2026/11/post-$code"))
            }

            assertEquals(LinkError.LINK_UNAVAILABLE, error.errorCode, "$code")
        }
        assertEquals(0, pages.pageRequests)
    }

    @Test
    fun `robots_txt의 일시 실패는 기억하지 않고 다음 링크에서 다시 받는다`() {
        pages.robots = MockResponse.Builder().code(503).build()
        assertFailsWith<AppException> { fetcher.fetch(localUrl("myblog.example/2026/11/a")) }
        pages.robots = MockResponse.Builder().code(404).build()
        web.enqueue(html(200, ARTICLE_HTML))

        val result = fetcher.fetch(localUrl("myblog.example/2026/11/b"))

        assertNull(result.miss)
        assertEquals(2, pages.robotsRequests)
    }

    @Test
    fun `robots_txt의 Crawl-delay가 길어도 허용한 주소는 받는다`() {
        pages.robots = robotsTxt("User-agent: *\nCrawl-delay: 600\nDisallow:")
        web.enqueue(html(200, ARTICLE_HTML))

        val result = fetcher.fetch(localUrl("myblog.example/2026/11/post"))

        assertNull(result.miss)
    }

    @Test
    fun `robots_txt가 429면 페이지를 요청하지 않고 '호출 한도' 예외를 던진다`() {
        pages.robots = MockResponse.Builder().code(429).build()

        val error = assertFailsWith<AppException> { fetcher.fetch(localUrl("myblog.example/2026/11/post")) }

        assertEquals(LinkError.LINK_RATE_LIMITED, error.errorCode)
        assertEquals(0, pages.pageRequests)
    }

    @Test
    fun `robots_txt의 호출 한도 초과는 기억하지 않고 다음 링크에서 다시 받는다`() {
        pages.robots = MockResponse.Builder().code(429).build()
        assertFailsWith<AppException> { fetcher.fetch(localUrl("myblog.example/2026/11/a")) }
        pages.robots = MockResponse.Builder().code(404).build()
        web.enqueue(html(200, ARTICLE_HTML))

        val result = fetcher.fetch(localUrl("myblog.example/2026/11/b"))

        assertNull(result.miss)
        assertEquals(2, pages.robotsRequests)
    }

    @Test
    fun `robots_txt가 우리 User-Agent를 버전까지 적어 막아도 받지 않는다`() {
        pages.robots = robotsTxt("User-agent: $TEST_USER_AGENT\nDisallow: /")

        val result = fetcher.fetch(localUrl("myblog.example/post"))

        assertEquals(FetchMiss.ROBOTS_DISALLOWED, result.miss)
    }

    @Test
    fun `봇 이름이 영문자·밑줄·하이픈이 아니거나 이름 뒤에 버전이 없으면 설정을 만들 수 없다`() {
        // robots.txt 의 이름(RFC 9309)은 영문자·`_`·`-` 만 쓴다. 숫자가 있으면 사이트가 적은 규칙과 맞지 않는다.
        val userAgents = listOf("Team1LinkBot/0.1", "Link Bot/1.0", "LinkBot", "/1.0", "LinkBot/1.0/extra")

        for (userAgent in userAgents) {
            assertFailsWith<IllegalArgumentException>(userAgent) { LinkFetchProperties(userAgent = userAgent) }
        }
    }

    @Test
    fun `전체 시간 상한이나 연결 풀 크기가 0 이하면 설정을 만들 수 없다`() {
        assertFailsWith<IllegalArgumentException> { LinkFetchProperties(totalTimeout = Duration.ZERO) }
        assertFailsWith<IllegalArgumentException> { LinkFetchProperties(totalTimeout = Duration.ofSeconds(-1)) }
        assertFailsWith<IllegalArgumentException> { LinkFetchProperties(maxConnections = 0) }
        assertFailsWith<IllegalArgumentException> { LinkFetchProperties(maxConnections = -1) }
    }

    @Test
    fun `봇 이름 뒤에 괄호로 봇 소개 주소를 붙일 수 있다`() {
        val properties = LinkFetchProperties(userAgent = "LinkBot/1.0 (+https://example.com/bot)")

        assertEquals("linkbot", properties.robotName)
    }

    @Test
    fun `호스트를 대문자나 끝의 점으로 적어도 robots_txt는 한 번만 받는다`() {
        repeat(2) { web.enqueue(html(200, ARTICLE_HTML)) }

        fetcher.fetch(localUrl("myblog.example/a"))
        fetcher.fetch(localUrl("MyBlog.Example./b"))

        assertEquals(1, pages.robotsRequests)
    }

    @Test
    fun `robots_txt는 기억해 두는 호스트와 같은 소문자·끝의 점 없는 호스트로 요청한다`() {
        web.enqueue(html(200, ARTICLE_HTML))

        fetcher.fetch(localUrl("MyBlog.Example./b"))

        val robots = assertNotNull(web.takeRequest(1, TimeUnit.SECONDS))
        assertEquals("/robots.txt", robots.url.encodedPath)
        assertEquals("myblog.example:${web.port}", robots.headers["Host"])
    }

    @Test
    fun `robots_txt가 막은 주소는 페이지를 요청하지 않고 robots 금지 누락을 돌려준다`() {
        pages.robots = robotsTxt("User-agent: *\nDisallow: /")

        val result = fetcher.fetch(localUrl("myblog.example/2026/11/post"))

        assertEquals(FetchMiss.ROBOTS_DISALLOWED, result.miss)
        assertEquals(Platform.OTHER, result.platform)
        assertEquals(CollectLevel.AUTO, result.collectLevel)
        assertNull(result.title)
        assertEquals(0, pages.pageRequests)
    }

    @Test
    fun `페이지가 다른 주소로 넘기면 따라가서 받고 최종 주소를 돌려준다`() {
        web.enqueue(redirect(localUrl("myblog.example/2026/11/new")))
        web.enqueue(html(200, ARTICLE_HTML))

        val result = fetcher.fetch(localUrl("myblog.example/2026/11/old"))

        assertEquals("글 제목", result.title)
        assertEquals(localUrl("myblog.example/2026/11/new"), result.finalUrl)
    }

    @Test
    fun `넘기는 주소가 상대 경로면 지금 주소를 기준으로 따라간다`() {
        web.enqueue(redirect("../12/new"))
        web.enqueue(html(200, ARTICLE_HTML))

        val result = fetcher.fetch(localUrl("myblog.example/2026/11/old"))

        takePageRequest()
        assertEquals("/2026/12/new", assertNotNull(takePageRequest()).url.encodedPath)
        assertEquals(localUrl("myblog.example/2026/12/new"), result.finalUrl)
    }

    @Test
    fun `경로가 없는 주소나 쿼리만 바꾸는 상대 주소도 RFC 3986대로 푼다`() {
        val cases = listOf(
            // 시작 주소, Location, 넘어간 주소
            Triple("http://myblog.example:${web.port}", "index.html", localUrl("myblog.example/index.html")),
            Triple(localUrl("myblog.example/post?page=1"), "?page=2", localUrl("myblog.example/post?page=2")),
        )

        for ((start, location, expected) in cases) {
            web.enqueue(redirect(location))
            web.enqueue(html(200, ARTICLE_HTML))
            val result = fetcher.fetch(start)

            assertEquals(expected, result.finalUrl, location)
        }
    }

    @Test
    fun `저장한 주소에 조각(#)이 있어도 쿼리만 바꾸는 상대 주소를 쿼리로 푼다`() {
        web.enqueue(redirect("?page=2"))
        web.enqueue(html(200, ARTICLE_HTML))

        val result = fetcher.fetch(localUrl("myblog.example/post#comments"))

        assertEquals(localUrl("myblog.example/post?page=2"), result.finalUrl)
    }

    @Test
    fun `붙여 넣은 주소에 인코딩하지 않은 한글이 있으면 UTF-8 퍼센트 인코딩으로 요청한다`() {
        // velog 처럼 글 주소에 한글 제목이 들어가는 사이트를 사용자가 한글이 보이는 형태로 붙여 넣는 경우다.
        web.enqueue(html(200, ARTICLE_HTML))

        val result = fetcher.fetch(localUrl("myblog.example/@someone/바뀐-서비스"))

        assertNull(result.miss)
        assertNotNull(web.takeRequest(1, TimeUnit.SECONDS))
        val page = assertNotNull(web.takeRequest(1, TimeUnit.SECONDS))
        assertEquals("/@someone/%EB%B0%94%EB%80%90-%EC%84%9C%EB%B9%84%EC%8A%A4", page.url.encodedPath)
        assertEquals(
            localUrl("myblog.example/@someone/%EB%B0%94%EB%80%90-%EC%84%9C%EB%B9%84%EC%8A%A4"),
            result.finalUrl,
        )
    }

    @Test
    fun `넘길 주소에 인코딩하지 않은 한글이 있으면 UTF-8로 읽어 따라간다`() {
        // 일부 서버는 Location 에 한글을 UTF-8 바이트 그대로 싣는다. 브라우저는 이를 UTF-8 로 읽어 따라간다.
        web.enqueue(MockResponse.Builder().code(301).addHeaderLenient("Location", "/태그/글").build())
        web.enqueue(html(200, ARTICLE_HTML))

        val result = fetcher.fetch(localUrl("myblog.example/old"))

        assertEquals(localUrl("myblog.example/%ED%83%9C%EA%B7%B8/%EA%B8%80"), result.finalUrl)
        assertNull(result.miss)
    }

    @Test
    fun `넘길 주소에 주소에 쓸 수 없는 ASCII 글자가 있으면 브라우저처럼 인코딩해 따라간다`() {
        val cases = listOf(
            "/search?q=a b" to "search?q=a%20b",
            "/tag/a|b" to "tag/a%7Cb",
            "/sale/100%off" to "sale/100%25off",
        )

        for ((location, expected) in cases) {
            web.enqueue(MockResponse.Builder().code(301).addHeaderLenient("Location", location).build())
            web.enqueue(html(200, ARTICLE_HTML))
            val result = fetcher.fetch(localUrl("myblog.example/old"))

            assertEquals(localUrl("myblog.example/$expected"), result.finalUrl, location)
        }
    }

    @Test
    fun `단축 주소가 블로그 글로 넘기면 넘어간 주소로 플랫폼을 정한다`() {
        web.enqueue(redirect(localUrl("someone.tistory.com/12")))
        web.enqueue(html(200, ARTICLE_HTML))

        val result = fetcher.fetch(localUrl("bit.ly/3abcXYZ"))

        assertEquals(Platform.BLOG, result.platform)
    }

    @Test
    fun `넘어간 곳이 요청하지 않는 곳이면 요청하지 않고 넘어간 주소와 요청 안 함 누락을 돌려준다`() {
        web.enqueue(redirect(localUrl("www.instagram.com/p/abc")))

        val result = fetcher.fetch(localUrl("bit.ly/3abcXYZ"))

        assertEquals(FetchMiss.NOT_REQUESTED, result.miss)
        assertEquals(localUrl("www.instagram.com/p/abc"), result.finalUrl)
        assertEquals(1, pages.pageRequests)
    }

    @Test
    fun `단축 주소가 지원하지 않는 링크로 넘기면 넘어간 곳의 사이트 이름을 제목으로 준다`() {
        web.enqueue(redirect(localUrl("www.coupang.com/vp/products/1")))

        val result = fetcher.fetch(localUrl("bit.ly/3abcXYZ"))

        assertEquals(FetchMiss.NOT_REQUESTED, result.miss)
        assertEquals("쿠팡", result.title)
    }

    @Test
    fun `링크만 남는 인스타그램 · 유튜브 채널은 제목을 주지 않는다`() {
        for (url in listOf("https://www.instagram.com/p/abc", "https://www.youtube.com/@someone")) {
            val result = fetcher.fetch(url)

            assertEquals(FetchMiss.NOT_REQUESTED, result.miss, url)
            assertNull(result.title, url)
        }
    }

    @Test
    fun `넘어간 곳이 유튜브 영상이면 oEmbed로 받는다`() {
        web.enqueue(redirect("https://www.youtube.com/watch?v=abc123def45"))
        youtube.enqueue(json(200, OEMBED_BODY))

        val result = fetcher.fetch(localUrl("bit.ly/3abcXYZ"))

        assertEquals(Platform.YOUTUBE, result.platform)
        assertEquals("영상 제목", result.title)
        assertEquals(1, pages.pageRequests)
    }

    @Test
    fun `넘어간 주소가 http·https가 아니거나 사용자 정보가 들어 있으면 요청하지 않는다`() {
        val locations = listOf("ftp://myblog.example/post", "http://user:pw@myblog.example:${web.port}/post")

        for (location in locations) {
            web.enqueue(redirect(location))
            val result = fetcher.fetch(localUrl("bit.ly/3abcXYZ"))

            assertEquals(FetchMiss.UNSAFE_ADDRESS, result.miss, location)
        }
        assertEquals(locations.size, pages.pageRequests)
    }

    @Test
    fun `넘어간 호스트의 robots_txt가 막으면 요청하지 않고 robots 금지 누락을 돌려준다`() {
        pages.robotsByHost["closed.example"] = robotsTxt("User-agent: *\nDisallow: /")
        web.enqueue(redirect(localUrl("closed.example/post")))

        val result = fetcher.fetch(localUrl("bit.ly/3abcXYZ"))

        assertEquals(FetchMiss.ROBOTS_DISALLOWED, result.miss)
        assertEquals(localUrl("closed.example/post"), result.finalUrl)
        assertEquals(1, pages.pageRequests)
    }

    @Test
    fun `다섯 번 넘긴 뒤에 오는 페이지는 받는다`() {
        for (n in 1..5) web.enqueue(redirect(localUrl("myblog.example/hop/$n")))
        web.enqueue(html(200, ARTICLE_HTML))

        val result = fetcher.fetch(localUrl("myblog.example/start"))

        assertNull(result.miss)
        assertEquals(localUrl("myblog.example/hop/5"), result.finalUrl)
    }

    @Test
    fun `여섯 번째로 넘기면 더 따라가지 않고 리다이렉트 초과 누락을 돌려준다`() {
        for (n in 1..6) web.enqueue(redirect(localUrl("myblog.example/hop/$n")))
        web.enqueue(html(200, ARTICLE_HTML))

        val result = fetcher.fetch(localUrl("myblog.example/start"))

        assertEquals(FetchMiss.TOO_MANY_REDIRECTS, result.miss)
        assertEquals(6, pages.pageRequests)
    }

    @Test
    fun `305처럼 새 주소를 뜻하지 않는 3xx는 Location이 있어도 따라가지 않는다`() {
        // 305 의 Location 은 거쳐 갈 프록시 주소다. 따라가면 프록시의 응답을 이 링크의 내용으로 받는다.
        web.enqueue(MockResponse.Builder().code(305).addHeader("Location", localUrl("proxy.example/")).build())
        web.enqueue(html(200, ARTICLE_HTML))

        val error = assertFailsWith<AppException> { fetcher.fetch(localUrl("myblog.example/post")) }

        assertEquals(LinkError.LINK_UNAVAILABLE, error.errorCode)
        assertEquals(1, pages.pageRequests)
    }

    @Test
    fun `넘길 주소가 없는 3xx 응답은 본문을 페이지로 읽지 않는다`() {
        web.enqueue(html(302, "<html><head><title>이동 중</title></head></html>"))

        val error = assertFailsWith<AppException> { fetcher.fetch(localUrl("myblog.example/post")) }

        assertEquals(LinkError.LINK_UNAVAILABLE, error.errorCode)
    }

    @Test
    fun `넘길 주소가 주소로 읽히지 않으면 요청하지 않고 위험한 주소 누락을 돌려준다`() {
        web.enqueue(redirect("http://[::1/post"))

        val result = fetcher.fetch(localUrl("bit.ly/3abcXYZ"))

        assertEquals(FetchMiss.UNSAFE_ADDRESS, result.miss)
        assertEquals(1, pages.pageRequests)
    }

    @Test
    fun `robots_txt가 다른 주소로 넘기면 따라가서 받은 규칙을 처음 호스트에 쓴다`() {
        pages.robotsByHost["myblog.example"] = redirect(localUrl("static.example/robots.txt"))
        pages.robotsByHost["static.example"] = robotsTxt("User-agent: *\nDisallow: /private")
        web.enqueue(html(200, ARTICLE_HTML))

        val open = fetcher.fetch(localUrl("myblog.example/post"))
        val closed = fetcher.fetch(localUrl("myblog.example/private/post"))

        assertNull(open.miss)
        assertEquals(FetchMiss.ROBOTS_DISALLOWED, closed.miss)
    }

    @Test
    fun `robots_txt가 다섯 번 넘긴 뒤에 주는 규칙은 지킨다`() {
        robotsRedirectChain(hops = 5, last = robotsTxt("User-agent: *\nDisallow: /"))

        val result = fetcher.fetch(localUrl("myblog.example/post"))

        assertEquals(FetchMiss.ROBOTS_DISALLOWED, result.miss)
    }

    @Test
    fun `robots_txt가 여섯 번째로 넘기면 더 따라가지 않고 robots_txt가 없는 것으로 본다`() {
        robotsRedirectChain(hops = 6, last = robotsTxt("User-agent: *\nDisallow: /"))
        web.enqueue(html(200, ARTICLE_HTML))

        val result = fetcher.fetch(localUrl("myblog.example/post"))

        assertNull(result.miss)
    }

    @Test
    fun `robots_txt가 받을 수 없는 주소로 넘기면 따라가지 않고 robots_txt가 없는 것으로 본다`() {
        val locations = listOf(
            "ftp://static.example/robots.txt",
            "http://user:pw@static.example:${web.port}/robots.txt",
            "http://[::1/robots.txt",
        )

        for ((i, location) in locations.withIndex()) {
            pages.robotsByHost["site$i.example"] = redirect(location)
            web.enqueue(html(200, ARTICLE_HTML))
            val result = fetcher.fetch(localUrl("site$i.example/post"))

            assertNull(result.miss, location)
        }
        assertEquals(locations.size, pages.robotsRequests)
    }

    @Test
    fun `robots_txt가 내부 IP로 해석되는 호스트로 넘기면 따라가지 않고 robots_txt가 없는 것으로 본다`() {
        val guarded = HttpLinkContentFetcher(
            LinkFetchProperties(userAgent = TEST_USER_AGENT),
            dnsResolver = FakeDnsResolver().apply { register("internal.example", InetAddress.getByName("10.0.0.5")) },
            localServerPorts = setOf(web.port),
        )
        pages.robotsByHost["myblog.example"] = redirect(localUrl("internal.example/robots.txt"))
        web.enqueue(html(200, ARTICLE_HTML))

        val result = guarded.fetch(localUrl("myblog.example/post"))

        assertNull(result.miss)
    }

    @Test
    fun `네이버 모바일 글 주소가 다른 글 주소 형태로 넘기면 모바일 주소로 되돌리지 않고 따라간다`() {
        // 되돌리면 같은 주소를 다시 요청해 같은 응답을 받으므로 리다이렉트 초과로 끝난다.
        val postView = "/PostView.naver?blogId=someone&logNo=223000000000"
        web.enqueue(redirect(postView))
        web.enqueue(html(200, ARTICLE_HTML))

        val result = fetcher.fetch(localUrl("m.blog.naver.com/someone/223000000000"))

        takePageRequest()
        assertEquals(postView, assertNotNull(takePageRequest()).target)
        assertNull(result.miss)
    }

    @Test
    fun `robots_txt가 새 주소 없이 3xx를 주면 페이지를 요청하지 않고 '받을 수 없음' 예외를 던진다`() {
        val responses = listOf(
            MockResponse.Builder().code(301).addHeader("Location", "").build(),
            MockResponse.Builder().code(302).build(),
            MockResponse.Builder().code(304).build(),
        )

        for ((i, response) in responses.withIndex()) {
            pages.robots = response

            val error = assertFailsWith<AppException>("$i") { fetcher.fetch(localUrl("myblog.example/post-$i")) }

            assertEquals(LinkError.LINK_UNAVAILABLE, error.errorCode, "$i")
        }
        assertEquals(0, pages.pageRequests)
    }

    @Test
    fun `네이버 주소를 거쳐 이미 요청한 모바일 주소로 되돌아가게 되면 바꾸지 않고 따라간다`() {
        // 모바일 → PC 글 → PC PostView 로 넘어갈 때, PostView 를 모바일로 바꾸면 처음 주소를 다시 요청하게 된다.
        val postView = "/PostView.naver?blogId=someone&logNo=223000000000"
        web.enqueue(redirect("http://blog.naver.com:${web.port}/someone/223000000000"))
        web.enqueue(redirect("http://blog.naver.com:${web.port}$postView"))
        web.enqueue(html(200, ARTICLE_HTML))

        val result = fetcher.fetch(localUrl("m.blog.naver.com/someone/223000000000"))

        repeat(2) { takePageRequest() }
        val third = assertNotNull(takePageRequest()).url
        assertEquals("blog.naver.com", third.host)
        assertEquals(postView, "${third.encodedPath}?${third.encodedQuery}")
        assertNull(result.miss)
    }

    @Test
    fun `호스트가 사설망 IP로 해석되면 요청하지 않고 위험한 주소 누락을 돌려준다`() {
        val guarded =
            HttpLinkContentFetcher(
                LinkFetchProperties(),
                dnsResolver = FakeDnsResolver(listOf(InetAddress.getByName("10.0.0.1"))),
            )

        val result = guarded.fetch("http://blog.example/post")

        assertEquals(FetchMiss.UNSAFE_ADDRESS, result.miss)
        assertEquals(Platform.OTHER, result.platform)
        assertEquals(CollectLevel.AUTO, result.collectLevel)
        assertEquals("http://blog.example/post", result.finalUrl)
        assertNull(result.title)
    }

    @Test
    fun `루프백·링크로컬·CGNAT·IPv6 내부 주소로 해석돼도 요청하지 않는다`() {
        val ips = listOf(
            "127.0.0.1", "172.16.0.1", "192.168.0.1", "169.254.169.254", "100.64.0.1", "0.0.0.0", "224.0.0.1",
            // 특수 용도 IPv4: 예약(240/4, 브로드캐스트 포함), 성능 시험(198.18/15), IETF 프로토콜(192.0.0/24)
            "240.0.0.1", "255.255.255.255", "198.18.0.10", "198.19.255.1", "192.0.0.1",
            // "::ffff:10.0.0.1" 은 문자열에서 만들면 JDK 가 IPv4 로 바꾼다. IPv6 객체로 온 경우는 따로 테스트한다.
            "::1", "fd00::1", "fe80::1", "::ffff:10.0.0.1", "::",
            // IPv4 를 품은 IPv6: NAT64(안이 내부 IPv4), IPv4-translated, NAT64 지역용, 6to4, Teredo, IPv4-compatible
            "64:ff9b::a9fe:a9fe", "64:ff9b::a00:1", "::ffff:0:a9fe:a9fe", "64:ff9b:1::1",
            "2002:a9fe:a9fe::1", "2001:0:4136:e378::1", "::127.0.0.1",
        )

        for (ip in ips) {
            val guarded =
                HttpLinkContentFetcher(
                    LinkFetchProperties(),
                    dnsResolver = FakeDnsResolver(listOf(InetAddress.getByName(ip))),
                )

            val result = guarded.fetch("http://blog.example/post")

            assertEquals(FetchMiss.UNSAFE_ADDRESS, result.miss, ip)
        }
    }

    @Test
    fun `http·https가 아니거나 80·443이 아닌 포트이거나 사용자 정보가 든 주소는 요청하지 않는다`() {
        val dns = FakeDnsResolver()
        val guarded = HttpLinkContentFetcher(LinkFetchProperties(), dnsResolver = dns)
        val urls = listOf(
            "ftp://blog.example/post",
            "file:///etc/passwd",
            "http://blog.example:8080/post",
            "https://blog.example:22/post",
            "http://user:pw@blog.example/post",
            // `_` 가 든 호스트는 JDK URI 가 호스트·포트를 비워 두고, Apache 는 그대로 연결한다.
            "http://a_b.example:8080/post",
            "http://user:pw@a_b.example/post",
        )

        for (url in urls) {
            val result = guarded.fetch(url)

            assertEquals(FetchMiss.UNSAFE_ADDRESS, result.miss, url)
        }
        // 주소 형태 검사에서 막혀 DNS 까지 오지 않는다. 오면 루프백이 내부 주소라 결과는 같아도 다른 검사에서 막힌 것이다.
        assertEquals(emptyList(), dns.resolvedHosts)
    }

    @Test
    fun `유튜브 영상 주소도 http·https가 아니거나 사용자 정보가 들어 있으면 oEmbed를 요청하지 않는다`() {
        val urls = listOf(
            "ftp://www.youtube.com/watch?v=abc123def45",
            "http://user:pw@youtu.be/abc123def45",
        )
        // 막히지 않으면 oEmbed 를 요청한다. 응답이 없어 기다리지 않게 넣어 둔다.
        repeat(2) { youtube.enqueue(json(200, OEMBED_BODY)) }

        for (url in urls) {
            val result = fetcher.fetch(url)

            assertEquals(FetchMiss.UNSAFE_ADDRESS, result.miss, url)
        }
        assertEquals(0, youtube.requestCount)
    }

    @Test
    fun `주소에 쓸 수 없는 글자가 들어 있어 주소로 읽히지 않으면 요청하지 않고 위험한 주소 누락을 돌려준다`() {
        val dns = FakeDnsResolver()
        val guarded = HttpLinkContentFetcher(LinkFetchProperties(), dnsResolver = dns)
        val urls = listOf(
            "http://blog.example/a b",
            "http://blog.example/a|b",
            "http://blog.example/{post}",
            "http://[::1/post",
        )

        for (url in urls) {
            val result = guarded.fetch(url)

            assertEquals(FetchMiss.UNSAFE_ADDRESS, result.miss, url)
        }
        // 주소 형태 검사에서 막혀 DNS 까지 오지 않는다. 오면 루프백이 내부 주소라 결과는 같아도 다른 검사에서 막힌 것이다.
        assertEquals(emptyList(), dns.resolvedHosts)
    }

    @Test
    fun `한글 도메인은 요청하지 않고 위험한 주소 누락을 돌려준다`() {
        // 공유 링크에 거의 없어 punycode 로 바꿔 받지 않는다. 경로의 한글은 받는다.
        val dns = FakeDnsResolver()
        val guarded = HttpLinkContentFetcher(LinkFetchProperties(), dnsResolver = dns)
        val urls = listOf(
            "http://한글.kr/글",
            "https://네이버.한국/",
        )

        for (url in urls) {
            val result = guarded.fetch(url)

            assertEquals(FetchMiss.UNSAFE_ADDRESS, result.miss, url)
        }
        assertEquals(emptyList(), dns.resolvedHosts)
    }

    @Test
    fun `유튜브 영상 주소도 주소로 읽히지 않으면 oEmbed를 요청하지 않는다`() {
        // 막히지 않으면 oEmbed 를 요청한다. 응답이 없어 기다리지 않게 넣어 둔다.
        youtube.enqueue(json(200, OEMBED_BODY))

        val result = fetcher.fetch("https://www.youtube.com/watch?v=abc123def45&t=1 2")

        assertEquals(FetchMiss.UNSAFE_ADDRESS, result.miss)
        assertEquals(0, youtube.requestCount)
    }

    @Test
    fun `주소에 내부 IP를 직접 써도 기본 해석기에서 막는다`() {
        val guarded = HttpLinkContentFetcher(LinkFetchProperties())
        val urls =
            listOf(
                "http://169.254.169.254/latest/meta-data/",
                "http://127.0.0.1/",
                "http://[::1]/",
                "http://10.0.0.1/admin",
            )

        for (url in urls) {
            val result = guarded.fetch(url)

            assertEquals(FetchMiss.UNSAFE_ADDRESS, result.miss, url)
        }
    }

    @Test
    fun `NAT64로 감싼 공인 IPv4는 위험한 주소로 보지 않는다`() {
        // IPv6 전용 망의 DNS64 는 IPv4 전용 사이트를 64:ff9b::/96 주소로 돌려준다. 안의 IPv4 는 203.0.113.10(문서용)이다.
        // 연결 전 검사는 해석한 IP 를 모두 본다. 통과하면 HttpClient 가 앞의 가짜 서버로 연결하므로 NAT64 주소로는 연결하지 않는다.
        val guarded = HttpLinkContentFetcher(
            LinkFetchProperties(userAgent = TEST_USER_AGENT),
            dnsResolver = FakeDnsResolver(
                listOf(InetAddress.getLoopbackAddress(), InetAddress.getByName("64:ff9b::cb00:710a")),
            ),
            localServerPorts = setOf(web.port),
        )
        web.enqueue(html(200, ARTICLE_HTML))

        val result = guarded.fetch(localUrl("news.example/a"))

        assertNull(result.miss)
        assertEquals(1, pages.pageRequests)
    }

    @Test
    fun `IPv6 객체로 온 IPv4-mapped 주소도 안의 IPv4로 검사한다`() {
        // 문자열이 아닌 바이트로 만들면 JDK 가 IPv4 로 바꾸지 않는다. ::ffff:169.254.169.254
        val mapped = Inet6Address.getByAddress(null, ByteArray(10) + byteArrayOf(-1, -1, -87, -2, -87, -2), null)
        val guarded = HttpLinkContentFetcher(LinkFetchProperties(), dnsResolver = FakeDnsResolver(listOf(mapped)))

        val result = guarded.fetch("http://blog.example/post")

        assertEquals(FetchMiss.UNSAFE_ADDRESS, result.miss)
    }

    @Test
    fun `페이지가 내부 IP로 해석되는 호스트로 넘기면 요청하지 않고 위험한 주소 누락을 돌려준다`() {
        val dns = FakeDnsResolver().apply { register("internal.example", InetAddress.getByName("10.0.0.5")) }
        val target = localUrl("internal.example/admin")
        web.enqueue(redirect(target))

        val result = fetcherWith(dns).fetch(localUrl("short.example/abc"))

        assertEquals(FetchMiss.UNSAFE_ADDRESS, result.miss)
        assertEquals(target, result.finalUrl)
        assertEquals(1, pages.pageRequests)
    }

    @Test
    fun `해석한 IP에 공인 IP와 내부 IP가 섞여 있으면 순서와 상관없이 요청하지 않는다`() {
        // 연결하기 전에 막히므로 문서용 공인 IP(203.0.113.10)로 실제 연결하지 않는다.
        val public = InetAddress.getByName("203.0.113.10")
        val internal = InetAddress.getByName("10.0.0.5")
        val dns = FakeDnsResolver().apply {
            register("public-first.example", public, internal)
            register("internal-first.example", internal, public)
        }
        val guarded = HttpLinkContentFetcher(LinkFetchProperties(), dnsResolver = dns)

        for (host in listOf("public-first.example", "internal-first.example")) {
            val result = guarded.fetch("http://$host/post")

            assertEquals(FetchMiss.UNSAFE_ADDRESS, result.miss, host)
        }
    }

    @Test
    fun `같은 호스트가 robots_txt 때는 공인 IP로, 페이지 때는 내부 IP로 해석되면 페이지를 요청하지 않는다`() {
        // 루프백은 이 테스트에서 공인 IP 자리다. robots.txt 연결을 닫게 해 페이지 요청이 새로 연결하며 다시 해석하게 한다.
        val dns = FakeDnsResolver().apply {
            registerSequence(
                "rebind.example",
                listOf(InetAddress.getLoopbackAddress()),
                listOf(InetAddress.getByName("10.0.0.5")),
            )
        }
        pages.robotsByHost["rebind.example"] = MockResponse.Builder().code(404).addHeader("Connection", "close").build()

        val result = fetcherWith(dns).fetch(localUrl("rebind.example/post"))

        assertEquals(FetchMiss.UNSAFE_ADDRESS, result.miss)
        assertEquals(1, pages.robotsRequests)
        assertEquals(0, pages.pageRequests)
        assertEquals(2, dns.resolvedHosts.count { it == "rebind.example" })
    }

    @Test
    fun `페이지가 80·443이 아닌 포트로 넘기면 요청하지 않고 위험한 주소 누락을 돌려준다`() {
        val dns = FakeDnsResolver()
        web.enqueue(redirect("http://other.example:8080/admin"))

        val result = fetcherWith(dns).fetch(localUrl("short.example/abc"))

        assertEquals(FetchMiss.UNSAFE_ADDRESS, result.miss)
        assertEquals("http://other.example:8080/admin", result.finalUrl)
        assertTrue("other.example" !in dns.resolvedHosts)
    }

    /** 웹 가짜 서버가 받은 다음 페이지 요청. robots.txt 요청은 건너뛴다. */
    private fun takePageRequest(): RecordedRequest? {
        while (true) {
            val request = web.takeRequest(1, TimeUnit.SECONDS) ?: return null
            if (request.url.encodedPath != "/robots.txt") return request
        }
    }

    /** `호스트/경로` 를 가짜 서버 포트의 주소로 만든다. 호스트는 [FakeDnsResolver] 가 가짜 서버로 보낸다. */
    private fun localUrl(hostAndPath: String): String =
        "http://${hostAndPath.substringBefore('/')}:${web.port}/${hostAndPath.substringAfter('/', "")}"

    private fun pageWithJsonLd(jsonLd: String): String =
        """<html><head><script type="application/ld+json">$jsonLd</script></head><body><p>본문</p></body></html>"""

    private fun json(code: Int, body: String): MockResponse = MockResponse.Builder()
        .code(code)
        .addHeader("Content-Type", "application/json;charset=UTF-8")
        .body(body)
        .build()

    private fun robotsTxt(body: String): MockResponse = MockResponse.Builder()
        .code(200)
        .setHeader("Content-Type", "text/plain")
        .body(body)
        .build()

    /** `myblog.example` 의 robots.txt 가 다른 호스트로 [hops] 번 넘긴 뒤 [last] 를 주게 한다. */
    private fun robotsRedirectChain(hops: Int, last: MockResponse) {
        val hosts = listOf("myblog.example") + (1..hops).map { "robots$it.example" }
        for ((from, to) in hosts.zipWithNext()) pages.robotsByHost[from] = redirect(localUrl("$to/robots.txt"))
        pages.robotsByHost[hosts.last()] = last
    }

    private fun redirect(location: String): MockResponse = MockResponse.Builder()
        .code(301)
        .addHeader("Location", location)
        .build()

    private fun html(code: Int, body: String): MockResponse = MockResponse.Builder()
        .code(code)
        .addHeader("Content-Type", "text/html;charset=UTF-8")
        .body(body)
        .build()

    companion object {
        private const val TEST_USER_AGENT = "TestBot/1.0"

        private val OEMBED_BODY = """
            {
              "title": "영상 제목",
              "author_name": "채널 이름",
              "thumbnail_url": "https://i.ytimg.com/vi/abc123def45/hqdefault.jpg"
            }
        """.trimIndent()

        private val ARTICLE_HTML = """
            <html>
              <head>
                <meta property="og:title" content="글 제목">
                <meta property="og:description" content="글 설명">
                <meta property="og:image" content="https://img.example.com/cover.jpg">
              </head>
              <body>
                <p>첫 문단입니다.</p>
                <p>둘째 문단입니다.</p>
              </body>
            </html>
        """.trimIndent()

        private val PLAIN_HTML = """
            <html>
              <head>
                <title>문서 제목</title>
                <meta name="description" content="메타 설명">
                <meta name="author" content="작성자 이름">
              </head>
              <body><p>본문</p></body>
            </html>
        """.trimIndent()

        private val NOISY_HTML = """
            <html>
              <head><title>제목</title><style>p { color: red; }</style></head>
              <body>
                <header>사이트 이름</header>
                <nav>홈 메뉴</nav>
                <p>본문 문단입니다.</p>
                <script>console.log("스크립트")</script>
                <noscript>스크립트를 켜세요</noscript>
                <svg><text>그림 글자</text></svg>
                <form><label>댓글 입력</label></form>
                <footer>저작권 안내</footer>
              </body>
            </html>
        """.trimIndent()
    }
}
