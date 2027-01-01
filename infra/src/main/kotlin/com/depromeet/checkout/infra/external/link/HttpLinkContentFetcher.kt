package com.depromeet.checkout.infra.external.link

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.common.error.ErrorCode
import com.depromeet.checkout.core.item.SavedItem
import com.depromeet.checkout.core.link.CollectLevel
import com.depromeet.checkout.core.link.FetchMiss
import com.depromeet.checkout.core.link.FetchedLink
import com.depromeet.checkout.core.link.LinkContentFetcher
import com.depromeet.checkout.core.link.LinkError
import com.depromeet.checkout.core.link.LinkSites
import com.depromeet.checkout.core.link.LinkSites.isUnder
import com.depromeet.checkout.core.link.Platform
import com.depromeet.checkout.infra.external.ExternalErrors
import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty
import org.apache.hc.client5.http.DnsResolver
import org.apache.hc.client5.http.SystemDefaultDnsResolver
import org.apache.hc.client5.http.config.ConnectionConfig
import org.apache.hc.client5.http.entity.DeflateInputStream
import org.apache.hc.client5.http.impl.classic.HttpClients
import org.apache.hc.client5.http.impl.io.ManagedHttpClientConnectionFactory
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder
import org.apache.hc.core5.http.config.Http1Config
import org.apache.hc.core5.http.io.EofSensorInputStream
import org.apache.hc.core5.util.TimeValue
import org.apache.hc.core5.util.Timeout
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.HttpStatusCode
import org.springframework.http.InvalidMediaTypeException
import org.springframework.http.MediaType
import org.springframework.http.client.ClientHttpResponse
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.web.client.ResourceAccessException
import org.springframework.web.client.RestClient
import org.springframework.web.util.UriComponentsBuilder
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.io.PushbackInputStream
import java.net.URI
import java.net.UnknownHostException
import java.net.http.HttpClient
import java.time.Clock
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.zip.GZIPInputStream

/**
 * 링크 수집기. 유튜브는 oEmbed(유튜브 공식 미리보기 API)로, 그 외는 웹 페이지 HTML 로 받는다. oEmbed 응답 DTO 는 이 파일 밖으로 내보내지 않는다.
 *
 * 웹 페이지는 [dnsResolver] 가 정한 IP 로 연결한다. 테스트는 모든 호스트를 가짜 서버로 보내는 해석기를 넣는다.
 * [localServerPorts] 는 루프백의 가짜 서버로 보내는 테스트만 쓴다. 비어 있지 않으면 루프백 IP 와 그 포트들을 더 받는다
 * (스킴·사용자 정보·다른 내부 IP·그 밖의 포트는 그대로 막는다). 설정 파일로는 켤 수 없게 생성자 인자로만 둔다.
 */
class HttpLinkContentFetcher(
    private val properties: LinkFetchProperties,
    dnsResolver: DnsResolver = SystemDefaultDnsResolver.INSTANCE,
    private val localServerPorts: Set<Int> = emptySet(),
    clock: Clock = Clock.systemUTC(),
) : LinkContentFetcher {
    private val oembedClient: RestClient = RestClient.builder()
        .requestFactory(
            JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(properties.connectTimeout).build(),
            ).apply { setReadTimeout(properties.readTimeout) },
        )
        .defaultHeader(HttpHeaders.USER_AGENT, properties.userAgent)
        .build()

    private val webClient: RestClient = RestClient.builder()
        .requestFactory(
            HttpComponentsClientHttpRequestFactory(
                HttpClients.custom()
                    .setConnectionManager(
                        PoolingHttpClientConnectionManagerBuilder.create()
                            .setDnsResolver(
                                PublicAddressOnly(dnsResolver, allowLoopback = localServerPorts.isNotEmpty()),
                            )
                            // 노션은 8KB 넘는 헤더 한 줄(Content-Security-Policy)을 보낸다. 기본 상한(8,192바이트)이면 받지 못한다.
                            .setConnectionFactory(
                                ManagedHttpClientConnectionFactory.builder()
                                    .http1Config(Http1Config.custom().setMaxLineLength(HEADER_LINE_MAX_BYTES).build())
                                    .build(),
                            )
                            .setMaxConnTotal(properties.maxConnections)
                            .setMaxConnPerRoute(properties.maxConnections)
                            .setDefaultConnectionConfig(
                                ConnectionConfig.custom()
                                    .setConnectTimeout(Timeout.of(properties.connectTimeout))
                                    .setSocketTimeout(Timeout.of(properties.readTimeout))
                                    // 쉬던 연결은 상대가 이미 끊었을 수 있어 다시 쓰기 전에 살아 있는지 본다.
                                    .setValidateAfterInactivity(IDLE_CONNECTION_CHECK_AFTER)
                                    .build(),
                            )
                            .build(),
                    )
                    .disableRedirectHandling()
                    // 기본 재시도는 Retry-After 만큼 상한 없이 기다린다. 다시 할지는 작업 재시도가 정한다.
                    .disableAutomaticRetries()
                    // 링크마다 따로 받는 요청이라 쿠키를 남기지 않는다. 남기면 다른 회원의 요청에 실린다.
                    .disableCookieManagement()
                    // 압축은 직접 푼다([decoded]). Apache 가 풀면 본문이 다른 스트림으로 감싸여 남은 본문을 버리지 못한다([exchangeThenDiscard]).
                    .disableContentCompression()
                    .build(),
            ),
        )
        // 브라우저나 다른 봇인 척하지 않고 우리 봇 이름을 밝힌다(oEmbed 도 같다). 사이트는 이 이름으로 robots.txt 규칙을 정한다.
        .defaultHeader(HttpHeaders.USER_AGENT, properties.userAgent)
        .defaultHeader(HttpHeaders.ACCEPT_ENCODING, ACCEPT_ENCODING)
        .build()

    private val robotsTxt = RobotsTxt(webClient, properties.robotName, localServerPorts, clock)

    /** 링크 하나를 받는 일을 따로 돌려 [LinkFetchProperties.totalTimeout] 에서 멈춘다. 가상 스레드라 링크마다 스레드를 만들어도 된다. */
    private val fetchExecutor = Executors.newVirtualThreadPerTaskExecutor()

    /**
     * 한 링크에 쓰는 전체 시간을 [LinkFetchProperties.totalTimeout] 으로 묶는다. 연결·읽기 제한은 요청마다 걸려서,
     * 조금씩 계속 보내는 서버나 이어지는 리다이렉트·연결 풀 대기는 그것만으로 끊기지 않는다.
     * 넘기면 받던 일을 인터럽트한다. 가상 스레드에서 막혀 있던 소켓 읽기는 인터럽트되면 소켓이 닫히고 끝난다.
     */
    override fun fetch(url: String): FetchedLink =
        withinTotalTimeout { fetch(url, requestedBefore = emptyList()) }.fitted()

    /**
     * 게시물의 대표 이미지만 robots.txt 를 확인하지 않고 받는다(팀 결정. 이미지 서버도 모든 봇을 막아 확인하면 썸네일을 둘 수 없다).
     * 그래서 인스타그램 이미지 서버가 아닌 주소는 요청하지 않고, 다른 주소로 넘겨도 따라가지 않는다.
     */
    override fun fetchPostImage(url: String): ByteArray? {
        val uri = try {
            URI.create(url)
        } catch (_: IllegalArgumentException) {
            return null
        }
        if (!uri.isAllowedForm(localServerPorts) || !uri.host.lowercase().isUnder(INSTAGRAM_IMAGE_DOMAINS)) return null
        return withinTotalTimeout {
            try {
                call(unknownHost = LinkError.LINK_NOT_FOUND) {
                    webClient.get().uri(uri).exchangeThenDiscard { response, body ->
                        when {
                            response.redirectLocation() != null -> null
                            !response.statusCode.is2xxSuccessful -> throw response.statusCode.asLinkException()
                            else -> body.value.readNBytes(IMAGE_MAX_BYTES + 1).takeIf { it.size <= IMAGE_MAX_BYTES }
                        }
                    }
                }
            } catch (e: ResourceAccessException) {
                if (e.cause !is UnsafeAddressException) throw e
                null
            }
        }
    }

    private fun <T> withinTotalTimeout(block: () -> T): T {
        val task = fetchExecutor.submit<T> { block() }
        return try {
            task.get(properties.totalTimeout.toNanos(), TimeUnit.NANOSECONDS)
        } catch (_: TimeoutException) {
            task.cancel(true)
            throw errors.unavailable("cause=TimeoutException")
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        } catch (e: InterruptedException) {
            task.cancel(true)
            Thread.currentThread().interrupt()
            throw errors.unavailable("cause=InterruptedException")
        }
    }

    /**
     * [url] 을 받는다. 다른 주소로 넘기는 응답은 한 링크에서 [MAX_REDIRECTS] 번까지 따라간다.
     * [requestedBefore] 는 이 링크에서 [url] 보다 먼저 요청한 주소들이다. 처음 주소면 비어 있다.
     */
    private fun fetch(url: String, requestedBefore: List<String>): FetchedLink {
        // 호스트조차 읽지 못하는 주소(닫히지 않은 `[` 등)는 플랫폼을 정할 수 없어 OTHER 로 두고 요청하지 않는다.
        val uri = try {
            UriComponentsBuilder.fromUriString(url).build()
        } catch (_: IllegalArgumentException) {
            return missed(url, Platform.OTHER, FetchMiss.UNSAFE_ADDRESS)
        }
        // 호스트는 대소문자를 가리지 않고, 끝의 점(`musinsa.com.`)은 같은 호스트다.
        val host = uri.host?.lowercase()?.removeSuffix(".").orEmpty()
        // 도메인 표는 저장과 함께 쓰려고 core 의 [LinkSites] 에 둔다.
        val platform = LinkSites.platformOf(host)
        val postUrl = LinkSites.instagramPostUrl(url)
        if (postUrl == null && LinkSites.isNotRequested(host)) return notRequested(url, Platform.OTHER)
        // 요청하는 경로(유튜브, 웹 페이지)로 보내기 전에 주소 형태를 검사한다. 쓸 수 없는 글자가 들어 있어 주소로 읽히지 않는 주소도 요청하지 않는다.
        val parsed = try {
            URI.create(url)
        } catch (_: IllegalArgumentException) {
            null
        }
        if (parsed?.isAllowedForm(localServerPorts) != true) return missed(url, platform, FetchMiss.UNSAFE_ADDRESS)
        if (postUrl != null) return fetchInstagramPost(postUrl, requestedBefore)
        if (platform == Platform.YOUTUBE) {
            // 유튜브는 oEmbed 만 쓴다. 영상이 아닌 주소(채널, 재생목록 등)는 페이지를 요청하지 않는다.
            val videoId = LinkSites.youtubeVideoId(url) ?: return notRequested(url, Platform.YOUTUBE)
            return fetchYouTubeVideo(url, videoId)
        }
        // 네이버 모바일 주소로 바꾼 결과가 이 링크에서 이미 요청한 주소면 바꾸지 않는다. 바꾸면 같은 요청과 같은 응답이 되풀이된다.
        val pageUrl = LinkSites.naverBlogMobileUrl(url)?.takeUnless { it in requestedBefore } ?: url
        return fetchWebPage(pageUrl, platform, requestedBefore)
    }

    private fun fetchYouTubeVideo(url: String, videoId: String): FetchedLink {
        val oembed = call {
            oembedClient.get()
                .uri("${properties.youtubeOembedUrl}?url={url}&format=json", "https://www.youtube.com/watch?v=$videoId")
                .retrieve()
                .body(YouTubeOembed::class.java)
        }
        return FetchedLink(
            finalUrl = url,
            platform = Platform.YOUTUBE,
            collectLevel = CollectLevel.AUTO,
            title = oembed?.title,
            author = oembed?.authorName,
            description = null,
            body = null,
            ogImageUrl = oembed?.thumbnailUrl,
            miss = null,
        )
    }

    /**
     * 인스타그램 게시물 · 릴스. 우리 봇 이름으로 로그인 없이 열고, robots.txt 는 확인하지 않는다(팀 결정, `docs/architecture.md` 10장).
     * 막히면 우회하지 않는다. 읽지 못한 게시물(4xx · 로그인 화면 등 게시물이 아닌 곳으로 넘김 · 미리보기 값 없음)은 오류가 아니라
     * 링크만 저장하는 결과다(PRD 4-1). 5xx · 시간 초과는 다른 링크처럼 예외로 던져 작업이 다시 시도한다.
     */
    private fun fetchInstagramPost(url: String, requestedBefore: List<String>): FetchedLink = try {
        val uri = URI.create(url)
        when (val response = requestPage(uri)) {
            is RawPage -> response.asInstagramPost(url)
            is ErrorStatus -> if (response.status.is4xxClientError) {
                unreadablePost(url, "status=${response.status.value()}")
            } else {
                throw response.status.asLinkException()
            }
            NotHtml -> unreadablePost(url, "HTML 이 아닌 응답이 왔다")
            is Redirect -> {
                val requested = requestedBefore + url
                val location = uri.resolveLocation(response.location)
                val next = location?.let { LinkSites.instagramPostUrl(it.toString()) }
                when {
                    location?.isInstagramLogin() == true -> unreadablePost(url, "로그인 화면으로 넘겼다")
                    next == null -> unreadablePost(url, "게시물이 아닌 곳으로 넘겼다")
                    next in requested || requested.size > MAX_REDIRECTS -> unreadablePost(url, "게시물끼리 되풀이해 넘겼다")
                    else -> fetch(next, requested)
                }
            }
        }
    } catch (e: ResourceAccessException) {
        if (e.cause !is UnsafeAddressException) throw e
        missed(url, Platform.OTHER, FetchMiss.UNSAFE_ADDRESS)
    }

    private fun RawPage.asInstagramPost(url: String): FetchedLink {
        val post = InstagramPostPage.of(parse(url)) ?: return unreadablePost(url, "미리보기 값이 없다: status=200")
        val text = post.text ?: return linkOnlyPost(url, FetchMiss.POST_WITHOUT_TEXT)
        return FetchedLink(
            finalUrl = url,
            platform = Platform.OTHER,
            collectLevel = CollectLevel.AUTO,
            title = post.title,
            author = null,
            description = null,
            body = text,
            ogImageUrl = post.imageUrl,
            miss = null,
            instagramPost = true,
        )
    }

    private fun fetchWebPage(url: String, platform: Platform, requestedBefore: List<String>): FetchedLink {
        // 요청에는 문자열이 아니라 주소 객체를 넘긴다. 문자열을 넘기면 다시 해석돼 검사한 것과 다른 주소가 될 수 있다.
        // 사용자가 붙여 넣은 주소의 한글은 브라우저처럼 UTF-8 퍼센트 인코딩으로 바꾼다. 그대로 두면 Apache 가 `?` 로 깨뜨려 보낸다.
        val uri = URI.create(percentEncodeForUri(url))
        return try {
            if (!robotsTxt.rulesFor(uri).isAllowed(url)) return missed(url, platform, FetchMiss.ROBOTS_DISALLOWED)
            fetchHtml(uri, platform, requestedBefore)
        } catch (e: ResourceAccessException) {
            if (e.cause !is UnsafeAddressException) throw e
            missed(url, platform, FetchMiss.UNSAFE_ADDRESS)
        }
    }

    private fun fetchHtml(uri: URI, platform: Platform, requestedBefore: List<String>): FetchedLink {
        val url = uri.toString()
        val page = when (val outcome = requestPage(uri)) {
            is Redirect -> {
                // 더 따라가지 않는다. 최종 주소는 마지막으로 요청한 주소다.
                if (requestedBefore.size == MAX_REDIRECTS) return missed(url, platform, FetchMiss.TOO_MANY_REDIRECTS)
                // 주소로 읽히지 않는 Location(공백 등 쓸 수 없는 글자)은 따라가지 않는다.
                val next =
                    uri.resolveLocation(outcome.location) ?: return missed(url, platform, FetchMiss.UNSAFE_ADDRESS)
                return fetch(next.toString(), requestedBefore + url)
            }
            // 노션은 봇 UA 로 요청한 비공개 페이지에 404 를 준다. 없는 페이지와 구분되지 않아 둘 다 비공개로 본다.
            is ErrorStatus -> if (platform == Platform.NOTION && outcome.status.value() == 404) {
                return privateNotion(url)
            } else {
                throw outcome.status.asLinkException()
            }
            NotHtml -> return missed(url, platform, FetchMiss.NOT_HTML)
            is RawPage -> outcome
        }
        val document = page.parse(url)
        return FetchedLink(
            finalUrl = url,
            // 목록에 없는 블로그도 페이지가 블로그 글이라고 밝히면 BLOG 다.
            platform = if (platform == Platform.OTHER && document.declaresBlog()) Platform.BLOG else platform,
            collectLevel = CollectLevel.AUTO,
            title = document.meta("property", "og:title") ?: document.title().ifBlank { null },
            // 글쓴이 이름(meta author, 블로그 주소의 계정)은 외부 AI 로 보내지 않아 뽑지 않는다.
            author = null,
            description = document.meta("property", "og:description") ?: document.meta("name", "description"),
            body = document.bodyText(),
            ogImageUrl = document.selectFirst("meta[property=og:image]")?.absUrl("content")?.ifBlank { null },
            miss = null,
        )
    }

    /** 페이지를 한 번 요청한다. 다른 주소로 넘기는 응답과 오류 응답도 그대로 돌려줘, 부른 쪽이 어떻게 할지 정한다. */
    private fun requestPage(uri: URI): WebResponse = call(unknownHost = LinkError.LINK_NOT_FOUND) {
        // 응답 변환기를 거치지 않고 바이트로 받는다. 변환기는 Content-Type 의 모르는 charset 에서 예외를 던진다.
        webClient.get().uri(uri).exchangeThenDiscard { response, body ->
            val location = response.redirectLocation()
            when {
                // 넘어간 주소는 처음 주소와 같은 길(요청 안 함, 주소 형태 검사, 유튜브, 플랫폼, 네이버 모바일 주소, robots.txt)을 다시 거친다.
                location != null -> Redirect(location)
                // 오류 응답과 새 주소로 넘기지 않는 3xx 는 받을 페이지가 없다. 3xx 의 본문은 안내 문구라 페이지로 읽지 않는다.
                !response.statusCode.is2xxSuccessful -> ErrorStatus(response.statusCode)
                // PDF·이미지 등은 HTML 로 읽으면 깨진 글자가 본문이 된다. 내용을 읽지 않는다.
                !response.headers.getFirst(HttpHeaders.CONTENT_TYPE).isHtmlOrUnknown() -> NotHtml
                // 끝없이 보내는 응답에 메모리를 다 쓰지 않게 앞부분만 읽는다. 제목·설명·대표 이미지는 보통 앞쪽 head 에 있다.
                // 압축한 응답은 푼 바이트로 센다.
                else -> RawPage(
                    response.headers.getFirst(HttpHeaders.CONTENT_TYPE),
                    body.value.readNBytes(PAGE_MAX_BYTES),
                )
            }
        }
    }
}

/**
 * 요청의 외부 오류를 내부 예외로 바꾼다. 링크에만 있는 규칙(아래와 [linkErrorOf])을 먼저 보고 나머지는 공통 매핑([ExternalErrors])을 따른다.
 * 연결 직전에 막은 내부 주소([UnsafeAddressException])는 외부 오류가 아니라 받지 않기로 한 경우라 그대로 던져, 부른 쪽이 위험한 주소 누락으로 바꾼다.
 * DNS 가 호스트를 찾지 못하면 [unknownHost] 를 던진다. 링크의 호스트(웹 페이지·robots.txt)는 없는 링크([LinkError.LINK_NOT_FOUND])로 보고,
 * 우리가 정한 호스트(oEmbed)는 받을 수 없음으로 둔다. 없는 도메인과 DNS 서버의 잠깐 오류는 같은 예외라 구분하지 않는다.
 */
internal fun <T> call(unknownHost: LinkError = LinkError.LINK_UNAVAILABLE, block: () -> T): T = errors.call(
    onResponse = { AppException(linkErrorOf(it.statusCode), "status=${it.statusCode.value()}") },
    onNoResponse = { e ->
        when (e.cause) {
            // UnsafeAddressException 도 UnknownHostException 이라 먼저 본다.
            is UnsafeAddressException -> e
            is UnknownHostException -> AppException(unknownHost, "cause=UnknownHostException")
            // 연결 · 읽기 실패는 Spring 이 ResourceAccessException 으로 감싸므로 원인의 종류(시간 초과 · 연결 거부 · TLS 실패)를 남긴다.
            // 원인의 메시지에는 주소가 들어 있어 넣지 않는다.
            else -> errors.unavailable("cause=${(e.cause ?: e).javaClass.simpleName}")
        }
    },
    block = block,
)

/**
 * 받은 값의 길이를 맞춘다. 모든 경로(유튜브, 웹 페이지)의 결과가 여기를 지난다.
 * 제목은 저장 칸([SavedItem.TITLE_MAX])에 맞춘다. 넘기면 저장할 때 예외가 나 작업이 실패한다.
 * 설명은 분석 입력이 너무 길어지지 않게 자른다. 본문은 LLM 실험(#47)이 넣은 길이와 같게 자른다.
 * 대표 이미지 주소는 잘리면 쓸 수 없어, 저장 칸([SavedItem.OG_IMAGE_URL_MAX])을 넘거나 http·https 가 아니면 버린다.
 */
private fun FetchedLink.fitted(): FetchedLink = copy(
    title = title?.take(SavedItem.TITLE_MAX),
    description = description?.take(DESCRIPTION_MAX),
    body = body?.take(BODY_MAX),
    ogImageUrl = ogImageUrl?.takeIf { it.length <= SavedItem.OG_IMAGE_URL_MAX && it.isWebUrl() },
)

private const val DESCRIPTION_MAX = 2_000

private const val BODY_MAX = 6_000

/** 없는 글로 보는 응답 상태. */
private val NOT_FOUND_STATUSES = setOf(404, 410)

private val errors = ExternalErrors(LinkError.LINK_RATE_LIMITED, LinkError.LINK_UNAVAILABLE)

/**
 * 받을 페이지가 없는 응답 상태(오류와 새 주소로 넘기지 않는 3xx)를 링크 오류로 바꾼다.
 * 429 를 뺀 4xx 는 다시 해도 소용없어 링크에만 있는 코드로 먼저 가르고, 429 · 5xx · 3xx 는 공통 매핑을 따른다.
 */
internal fun linkErrorOf(status: HttpStatusCode): ErrorCode = when {
    status.value() in NOT_FOUND_STATUSES -> LinkError.LINK_NOT_FOUND
    status.is4xxClientError && status.value() != HttpStatus.TOO_MANY_REQUESTS.value() -> LinkError.LINK_BLOCKED
    else -> errors.codeOf(status.value())
}

private fun HttpStatusCode.asLinkException() = AppException(linkErrorOf(this), "status=${value()}")

/** 비공개 노션 페이지의 결과. 주소의 제목 조각만 제목으로 쓴다. */
private fun privateNotion(url: String) = FetchedLink(
    finalUrl = url,
    platform = Platform.NOTION,
    collectLevel = CollectLevel.AUTO,
    title = notionTitleFragment(url),
    author = null,
    description = null,
    body = null,
    ogImageUrl = null,
    miss = FetchMiss.BLOCKED,
)

/**
 * 응답 헤더 한 줄의 상한. Apache HttpCore 5.4 의 기본값은 8,192바이트다(`Http1Config.DEFAULT.maxLineLength`).
 * 노션 공개 페이지의 Content-Security-Policy 한 줄이 8,637~10,772바이트였다(12/2, 노션 링크 6개 측정).
 * 넉넉히 두되 끝없는 헤더에 메모리를 다 쓰지 않게 막는다.
 */
private const val HEADER_LINE_MAX_BYTES = 64 * 1024

/** 이만큼 쉰 연결은 다시 쓰기 전에 살아 있는지 본다. */
private val IDLE_CONNECTION_CHECK_AFTER: TimeValue = TimeValue.ofSeconds(2)

/** 웹 페이지를 읽는 상한. 11/22 측정에서 가장 큰 페이지는 748KB 였다. */
private const val PAGE_MAX_BYTES = 3 * 1024 * 1024

/** 대표 이미지 파일의 상한. 시험한 게시물 48개는 모두 110KB 아래였다. */
private const val IMAGE_MAX_BYTES = 10 * 1024 * 1024

private val INSTAGRAM_DOMAINS = setOf("instagram.com")

/** 인스타그램이 이미지를 두는 서버. */
private val INSTAGRAM_IMAGE_DOMAINS = setOf("cdninstagram.com", "fbcdn.net")

/** 한 링크에서 따라가는 리다이렉트 수. 단축 주소 → https → 최종 주소처럼 이어져도 이 안에 든다. */
internal const val MAX_REDIRECTS = 5

/** 요청할 경로였지만 내용을 받지 못한 결과. 수집 수준은 경로로 정한 그대로(AUTO)이고, 받지 못한 이유는 [miss] 다. */
private fun missed(url: String, platform: Platform, miss: FetchMiss) = FetchedLink(
    finalUrl = url,
    platform = platform,
    collectLevel = CollectLevel.AUTO,
    title = null,
    author = null,
    description = null,
    body = null,
    ogImageUrl = null,
    miss = miss,
)

/**
 * 요청하지 않은 링크의 결과. 수집 수준은 경로로 정하므로 LINK_MEMO 다.
 * 지원하지 않는 링크면 사이트 이름을 제목으로 준다. 단축 주소에서 넘어온 링크는 저장할 때 이름을 몰랐으므로 여기서 붙는다.
 */
private fun notRequested(url: String, platform: Platform) = FetchedLink(
    finalUrl = url,
    platform = platform,
    collectLevel = CollectLevel.LINK_MEMO,
    title = LinkSites.siteTitle(url),
    author = null,
    description = null,
    body = null,
    ogImageUrl = null,
    miss = FetchMiss.NOT_REQUESTED,
)

/** 링크만 저장하는 인스타그램 게시물의 결과. 요청하는 주소지만 정리할 글이 없어 수집 수준을 LINK_MEMO 로 준다. */
private fun linkOnlyPost(url: String, miss: FetchMiss) = FetchedLink(
    finalUrl = url,
    platform = Platform.OTHER,
    collectLevel = CollectLevel.LINK_MEMO,
    title = null,
    author = null,
    description = null,
    body = null,
    ogImageUrl = null,
    miss = miss,
)

/** 읽지 못한 게시물의 결과. 막힌 것인지 없는 게시물인지 로그에서 가르도록 [detail] 에 무엇을 받았는지 적는다. 주소는 넣지 않는다. */
private fun unreadablePost(url: String, detail: String) =
    linkOnlyPost(url, FetchMiss.POST_UNREADABLE).copy(missDetail = detail)

/** 인스타그램이 로그인하라고 넘기는 주소인지. */
private fun URI.isInstagramLogin(): Boolean =
    host?.lowercase()?.isUnder(INSTAGRAM_DOMAINS) == true && path.orEmpty().startsWith("/accounts/login")

/** 웹 페이지 요청의 응답. 받은 페이지, 다른 주소로 넘기는 응답, 오류 응답, HTML 이 아닌 응답이다. */
private sealed interface WebResponse

/** 오류 응답이거나 새 주소로 넘기지 않는 3xx. */
private class ErrorStatus(val status: HttpStatusCode) : WebResponse

/** 다른 주소로 넘기는 응답(3xx)의 Location 값. 상대 주소일 수 있다. */
internal class Redirect(val location: String) :
    WebResponse,
    RobotsResponse

/**
 * 요청을 보내 [read] 로 응답을 읽고, 어느 분기(리다이렉트·오류·HTML 아님·앞부분만 읽음)로 끝나든 남은 본문은 받지 않고 연결을 버린다.
 * 응답을 닫을 때 Spring 은 연결을 다시 쓰려고 남은 본문을 끝까지 읽는다(`HttpComponentsClientHttpResponse.close`).
 * 큰 본문이면 그동안 전체 시간 상한을 다 쓰고, 상태 코드로 정했어야 할 결과가 '받을 수 없음'으로 바뀐다.
 * [read] 가 받는 본문은 Content-Encoding 대로 푼 것이고, 읽을 때 처음 연다.
 */
internal fun <T> RestClient.RequestHeadersSpec<*>.exchangeThenDiscard(
    read: (response: ClientHttpResponse, body: Lazy<InputStream>) -> T,
): T = exchange { _, response ->
    val raw = response.body
    try {
        read(response, lazy { raw.decoded(response.headers.getFirst(HttpHeaders.CONTENT_ENCODING)) })
    } finally {
        raw.discardRest()
    }
}

/**
 * 남은 본문을 받지 않고 연결을 버린다. 끝까지 읽은 본문이면 아무 일도 하지 않아 연결을 다시 쓴다.
 * 버릴 수 있는 것은 Apache 가 준 본문 스트림([EofSensorInputStream])뿐이다. Apache 의 압축 풀기를 끈 것도 그래서다.
 * 본문이 없는 응답은 Spring 이 빈 스트림을 줘 버릴 것이 없다.
 */
private fun InputStream.discardRest() {
    (this as? EofSensorInputStream)?.abort()
}

/** 요청에 싣는 Accept-Encoding. [decoded] 가 푸는 것만 적는다. */
private const val ACCEPT_ENCODING = "gzip, deflate"

/**
 * Content-Encoding 대로 본문을 푼다. 여러 번 압축했으면 적힌 순서의 반대로 푼다.
 * 압축했다고 밝혔어도 본문이 비어 있으면 풀지 않는다(빈 robots.txt·페이지). 풀려고 하면 머리가 없어 예외가 난다.
 * 요청에 적지 않은 인코딩(br 등)이면 읽을 수 없어 [IOException] 을 던진다. 응답을 받을 수 없는 것으로 끝난다.
 */
private fun InputStream.decoded(contentEncoding: String?): InputStream {
    val codings = contentEncoding.orEmpty()
        .split(',')
        .map { it.trim().lowercase() }
        .filter { it.isNotEmpty() && it != "identity" }
    if (codings.isEmpty()) return this
    val stream = PushbackInputStream(this)
    val first = stream.read()
    if (first == -1) return stream
    stream.unread(first)
    return codings.foldRight<String, InputStream>(stream) { coding, encoded ->
        when (coding) {
            "gzip", "x-gzip" -> GZIPInputStream(encoded)
            // 이름은 zlib 형식이지만 zlib 머리 없이 보내는 서버도 있다. Apache 의 것은 둘 다 읽는다.
            "deflate" -> DeflateInputStream(encoded)
            else -> throw IOException("unsupported Content-Encoding: $coding")
        }
    }
}

/** HTML 이 아닌 응답. 내용은 읽지 않았다. */
private object NotHtml : WebResponse

/** 변환하지 않은 웹 페이지 응답. */
private class RawPage(private val contentType: String?, private val body: ByteArray) : WebResponse {
    fun parse(url: String): Document = Jsoup.parse(ByteArrayInputStream(body), charset(), url)

    /** 헤더의 문자 인코딩. 없거나 모르는 값이면 null 로 두어 jsoup 이 페이지의 meta charset 으로 정하게 한다. */
    private fun charset(): String? = try {
        contentType?.let { MediaType.parseMediaType(it).charset?.name() }
    } catch (_: InvalidMediaTypeException) {
        null
    }
}

@JsonIgnoreProperties(ignoreUnknown = true)
private data class YouTubeOembed(
    val title: String?,
    @JsonProperty("author_name") val authorName: String?,
    @JsonProperty("thumbnail_url") val thumbnailUrl: String?,
)
