package com.depromeet.checkout.infra.external.link

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.item.CollectLevel
import com.depromeet.checkout.core.item.FetchMiss
import com.depromeet.checkout.core.item.FetchedLink
import com.depromeet.checkout.core.item.LinkContentFetcher
import com.depromeet.checkout.core.item.LinkError
import com.depromeet.checkout.core.item.LinkSites
import com.depromeet.checkout.core.item.Platform
import com.depromeet.checkout.core.item.SavedItem
import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty
import crawlercommons.robots.BaseRobotRules
import crawlercommons.robots.SimpleRobotRules
import crawlercommons.robots.SimpleRobotRulesParser
import org.apache.hc.client5.http.DnsResolver
import org.apache.hc.client5.http.SystemDefaultDnsResolver
import org.apache.hc.client5.http.config.ConnectionConfig
import org.apache.hc.client5.http.entity.DeflateInputStream
import org.apache.hc.client5.http.impl.classic.HttpClients
import org.apache.hc.client5.http.impl.io.ManagedHttpClientConnectionFactory
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder
import org.apache.hc.client5.http.utils.URIUtils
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
import org.springframework.web.client.RestClientException
import org.springframework.web.client.RestClientResponseException
import org.springframework.web.util.UriComponentsBuilder
import org.springframework.web.util.UriUtils
import tools.jackson.core.JacksonException
import tools.jackson.core.json.JsonReadFeature
import tools.jackson.databind.DeserializationFeature
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.io.PushbackInputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.URI
import java.net.UnknownHostException
import java.net.http.HttpClient
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.time.Clock
import java.time.Duration
import java.time.Instant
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
    private val clock: Clock = Clock.systemUTC(),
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

    /** 링크 하나를 받는 일을 따로 돌려 [LinkFetchProperties.totalTimeout] 에서 멈춘다. 가상 스레드라 링크마다 스레드를 만들어도 된다. */
    private val fetchExecutor = Executors.newVirtualThreadPerTaskExecutor()

    /**
     * 한 링크에 쓰는 전체 시간을 [LinkFetchProperties.totalTimeout] 으로 묶는다. 연결·읽기 제한은 요청마다 걸려서,
     * 조금씩 계속 보내는 서버나 이어지는 리다이렉트·연결 풀 대기는 그것만으로 끊기지 않는다.
     * 넘기면 받던 일을 인터럽트한다. 가상 스레드에서 막혀 있던 소켓 읽기는 인터럽트되면 소켓이 닫히고 끝난다.
     */
    override fun fetch(url: String): FetchedLink {
        val task = fetchExecutor.submit<FetchedLink> { fetch(url, requestedBefore = emptyList()) }
        val link = try {
            task.get(properties.totalTimeout.toNanos(), TimeUnit.NANOSECONDS)
        } catch (_: TimeoutException) {
            task.cancel(true)
            throw AppException(LinkError.LINK_UNAVAILABLE, "cause=TimeoutException")
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        } catch (e: InterruptedException) {
            task.cancel(true)
            Thread.currentThread().interrupt()
            throw AppException(LinkError.LINK_UNAVAILABLE, "cause=InterruptedException")
        }
        return link.fitted()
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
        if (LinkSites.isNotRequested(host)) return notRequested(url, Platform.OTHER)
        // 요청하는 경로(유튜브, 웹 페이지)로 보내기 전에 주소 형태를 검사한다. 쓸 수 없는 글자가 들어 있어 주소로 읽히지 않는 주소도 요청하지 않는다.
        val parsed = try {
            URI.create(url)
        } catch (_: IllegalArgumentException) {
            null
        }
        if (parsed?.isAllowedForm() != true) return missed(url, platform, FetchMiss.UNSAFE_ADDRESS)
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
     * 요청의 외부 오류를 내부 예외로 바꾼다. 호출 한도 초과(429)는 다른 오류와 구분한다.
     * 원인 예외는 붙이지 않는다. 원인의 메시지에 요청 주소가 들어 있어 에러 로그에 그대로 찍히기 때문이다.
     * 연결 직전에 막은 내부 주소([UnsafeAddressException])는 외부 오류가 아니라 받지 않기로 한 경우라 그대로 던져, 부른 쪽이 위험한 주소 누락으로 바꾼다.
     * DNS 가 호스트를 찾지 못하면 [unknownHost] 를 던진다. 링크의 호스트(웹 페이지·robots.txt)는 없는 링크([LinkError.LINK_NOT_FOUND])로 보고,
     * 우리가 정한 호스트(oEmbed)는 받을 수 없음으로 둔다. 없는 도메인과 DNS 서버의 잠깐 오류는 같은 예외라 구분하지 않는다.
     */
    private fun <T> call(unknownHost: LinkError = LinkError.LINK_UNAVAILABLE, block: () -> T): T = try {
        block()
    } catch (e: RestClientResponseException) {
        throw AppException(e.statusCode.toLinkError() ?: LinkError.LINK_UNAVAILABLE, "status=${e.statusCode.value()}")
    } catch (e: RestClientException) {
        when (e.cause) {
            // UnsafeAddressException 도 UnknownHostException 이라 먼저 본다.
            is UnsafeAddressException -> throw e
            is UnknownHostException -> throw AppException(unknownHost, "cause=UnknownHostException")
            // 연결 · 읽기 실패는 Spring 이 ResourceAccessException 으로 감싸므로 원인의 종류(시간 초과 · 연결 거부 · TLS 실패)를 남긴다.
            // 원인의 메시지에는 주소가 들어 있어 넣지 않는다.
            else -> throw AppException(LinkError.LINK_UNAVAILABLE, "cause=${(e.cause ?: e).javaClass.simpleName}")
        }
    }

    private fun fetchWebPage(url: String, platform: Platform, requestedBefore: List<String>): FetchedLink {
        // 요청에는 문자열이 아니라 주소 객체를 넘긴다. 문자열을 넘기면 다시 해석돼 검사한 것과 다른 주소가 될 수 있다.
        // 사용자가 붙여 넣은 주소의 한글은 브라우저처럼 UTF-8 퍼센트 인코딩으로 바꾼다. 그대로 두면 Apache 가 `?` 로 깨뜨려 보낸다.
        val uri = URI.create(percentEncodeForUri(url))
        return try {
            if (!robotsRules(uri).isAllowed(url)) return missed(url, platform, FetchMiss.ROBOTS_DISALLOWED)
            fetchHtml(uri, platform, requestedBefore)
        } catch (e: ResourceAccessException) {
            if (e.cause !is UnsafeAddressException) throw e
            missed(url, platform, FetchMiss.UNSAFE_ADDRESS)
        }
    }

    /**
     * http·https 이고 포트가 80·443(생략 포함)이며 사용자 정보(`user:pw@`)가 없는 주소만 받는다. 가짜 서버 테스트는 그 서버의 포트도 받는다.
     * 호스트를 읽지 못한 주소(`a_b.example:8080` 처럼 `_` 가 든 호스트)는 JDK 가 포트·사용자 정보를 비워 두지만 Apache 는 그대로 연결하므로 받지 않는다.
     */
    private fun URI.isAllowedForm(): Boolean = host != null &&
        scheme?.lowercase() in WEB_SCHEMES &&
        rawUserInfo == null &&
        (port in WEB_PORTS || port in localServerPorts)

    /** 호스트(스킴·호스트·포트)마다 받은 robots.txt 규칙과 받은 시각. 오래 안 쓴 것부터 [ROBOTS_CACHE_SIZE] 개를 넘으면 버린다. */
    private val robotsCache = object : LinkedHashMap<String, CachedRobots>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedRobots>) = size > ROBOTS_CACHE_SIZE
    }

    /** 그 호스트의 robots.txt 규칙. [ROBOTS_TTL] 동안 다시 받지 않는다. */
    private fun robotsRules(uri: URI): BaseRobotRules {
        // 기억해 두는 키와 요청하는 주소를 같은 값으로 쓴다. 다르면 다른 주소에서 받은 규칙이 이 호스트의 규칙으로 기억된다.
        val robotsUrl = robotsUrlOf(uri)
        val key = robotsUrl.toString()
        val now = clock.instant()
        synchronized(robotsCache) { robotsCache[key] }
            ?.takeIf { it.fetchedAt.plus(ROBOTS_TTL).isAfter(now) }
            ?.let { return it.rules }
        // 일시 실패(429·5xx 등)는 예외로 나가 여기까지 오지 않으므로 기억하지 않는다. 기억하면 서버가 잠깐 오류를 낸 호스트를 24시간 막는다.
        val rules = fetchRobotsRules(robotsUrl)
        synchronized(robotsCache) { robotsCache[key] = CachedRobots(rules, now) }
        return rules
    }

    /**
     * robots.txt 를 받아 해석한다. 2xx 가 아니면 상태 코드로 정한다(RFC 9309).
     * 4xx(429 제외)는 robots.txt 가 없는 것으로 보고 모두 허용한다.
     * 429·5xx 와 새 주소로 넘기지 않는 3xx(Location 없음, 304·305 등)는 일시 실패다. 규칙을 모르니 페이지를 받지 않고,
     * 웹 페이지 응답과 같은 링크 오류 예외(429 는 호출 한도, 나머지는 받을 수 없음)를 던져 분석이 다시 하게 한다.
     * 다른 주소로 넘기면 [redirectsLeft] 번까지 따라가서 받은 규칙을 처음 호스트의 규칙으로 쓴다. 다른 호스트로 넘어가도 따라간다.
     * 그보다 많이 넘기거나 받을 수 없는 주소로 넘기면 robots.txt 가 없는 것(모두 허용)으로 본다.
     */
    private fun fetchRobotsRules(robotsUrl: URI, redirectsLeft: Int = MAX_REDIRECTS): BaseRobotRules {
        val outcome = call(unknownHost = LinkError.LINK_NOT_FOUND) {
            webClient.get().uri(robotsUrl).exchangeThenDiscard { response, body ->
                val location = response.redirectLocation()
                when {
                    location != null -> Redirect(location)
                    response.statusCode.is2xxSuccessful -> RobotsRules(
                        ROBOTS_PARSER.parseContent(
                            robotsUrl.toString(),
                            body.value.readRobotsTxt(),
                            response.headers.getFirst(HttpHeaders.CONTENT_TYPE),
                            listOf(properties.robotName),
                        ),
                    )
                    // 호출 한도 초과(429)는 4xx 지만 일시 실패라 아래로 보낸다. 모두 허용으로 두면 막힌 주소도 받게 된다.
                    response.statusCode.is4xxClientError && response.statusCode.value() != 429 ->
                        RobotsRules(ROBOTS_PARSER.failedFetch(response.statusCode.value()))
                    else -> throw AppException(
                        response.statusCode.toLinkError() ?: LinkError.LINK_UNAVAILABLE,
                        "robots.txt 를 받지 못했다: status=${response.statusCode.value()}",
                    )
                }
            }
        }
        return when (outcome) {
            is Redirect -> {
                if (redirectsLeft == 0) return ROBOTS_UNAVAILABLE
                // 넘어간 주소도 처음 주소와 같은 형태 검사를 거친다. 받을 수 없는 주소면 robots.txt 가 없는 것으로 본다.
                val next = robotsUrl.resolveLocation(outcome.location) ?: return ROBOTS_UNAVAILABLE
                if (!next.isAllowedForm()) return ROBOTS_UNAVAILABLE
                try {
                    fetchRobotsRules(next, redirectsLeft - 1)
                } catch (e: ResourceAccessException) {
                    // 넘어간 호스트가 내부 IP 면 받을 수 없는 주소다. 페이지 주소는 안전하므로 페이지까지 막지 않는다.
                    if (e.cause !is UnsafeAddressException) throw e
                    ROBOTS_UNAVAILABLE
                } catch (e: AppException) {
                    // 넘어간 호스트가 없는 도메인이어도 받을 수 없는 주소다. 페이지의 호스트는 있으므로 페이지까지 없는 링크로 끝내지 않는다.
                    // robots.txt 의 404·410 은 규칙(모두 허용)이 되므로 여기 오는 LINK_NOT_FOUND 는 없는 도메인뿐이다.
                    if (e.errorCode != LinkError.LINK_NOT_FOUND) throw e
                    ROBOTS_UNAVAILABLE
                }
            }
            is RobotsRules -> outcome.rules
        }
    }

    private fun fetchHtml(uri: URI, platform: Platform, requestedBefore: List<String>): FetchedLink {
        val url = uri.toString()
        // 응답 변환기를 거치지 않고 바이트로 받는다. 변환기는 Content-Type 의 모르는 charset 에서 예외를 던진다.
        val outcome = call(unknownHost = LinkError.LINK_NOT_FOUND) {
            webClient.get().uri(uri).exchangeThenDiscard { response, body ->
                val location = response.redirectLocation()
                when {
                    // 넘어간 주소는 처음 주소와 같은 길(요청 안 함, 주소 형태 검사, 유튜브, 플랫폼, 네이버 모바일 주소, robots.txt)을 다시 거친다.
                    location != null -> Redirect(location)
                    // 노션은 봇 UA 로 요청한 비공개 페이지에 404 를 준다. 없는 페이지와 구분되지 않아 둘 다 비공개로 본다.
                    platform == Platform.NOTION && response.statusCode.value() == 404 -> null
                    // 오류 응답과 새 주소로 넘기지 않는 3xx 는 받을 페이지가 없다. 3xx 의 본문은 안내 문구라 페이지로 읽지 않는다.
                    !response.statusCode.is2xxSuccessful -> throw AppException(
                        response.statusCode.toLinkError() ?: LinkError.LINK_UNAVAILABLE,
                        "status=${response.statusCode.value()}",
                    )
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
        } ?: return privateNotion(url)
        val page = when (outcome) {
            is Redirect -> {
                // 더 따라가지 않는다. 최종 주소는 마지막으로 요청한 주소다.
                if (requestedBefore.size == MAX_REDIRECTS) return missed(url, platform, FetchMiss.TOO_MANY_REDIRECTS)
                // 주소로 읽히지 않는 Location(공백 등 쓸 수 없는 글자)은 따라가지 않는다.
                val next =
                    uri.resolveLocation(outcome.location) ?: return missed(url, platform, FetchMiss.UNSAFE_ADDRESS)
                return fetch(next.toString(), requestedBefore + url)
            }
            NotHtml -> return missed(url, platform, FetchMiss.NOT_HTML)
            is RawPage -> outcome
        }
        val document = Jsoup.parse(ByteArrayInputStream(page.body), page.charset(), url)
        return FetchedLink(
            finalUrl = url,
            // 목록에 없는 블로그도 페이지가 블로그 글이라고 밝히면 BLOG 다.
            platform = if (platform == Platform.OTHER && document.declaresBlog()) Platform.BLOG else platform,
            collectLevel = CollectLevel.AUTO,
            title = document.meta("property", "og:title") ?: document.title().ifBlank { null },
            author = document.meta("name", "author") ?: accountInUrl(url),
            description = document.meta("property", "og:description") ?: document.meta("name", "description"),
            body = document.bodyText(),
            ogImageUrl = document.selectFirst("meta[property=og:image]")?.absUrl("content")?.ifBlank { null },
            miss = null,
        )
    }
}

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

private fun String.isWebUrl(): Boolean = WEB_SCHEMES.any { startsWith("$it://", ignoreCase = true) }

private const val DESCRIPTION_MAX = 2_000

private const val BODY_MAX = 6_000

/** 없는 글로 보는 응답 상태. */
private val NOT_FOUND_STATUSES = setOf(404, 410)

/** 오류 응답 상태를 링크 오류로 바꾼다. 오류가 아니면 null 이다. 4xx 는 다시 해도 소용없고, 429 와 5xx 는 다시 하면 될 수 있다. */
private fun HttpStatusCode.toLinkError(): LinkError? = when {
    value() in NOT_FOUND_STATUSES -> LinkError.LINK_NOT_FOUND
    value() == HttpStatus.TOO_MANY_REQUESTS.value() -> LinkError.LINK_RATE_LIMITED
    is4xxClientError -> LinkError.LINK_BLOCKED
    isError -> LinkError.LINK_UNAVAILABLE
    else -> null
}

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

/** 노션 주소 끝의 `{제목}-{페이지 ID 32자}` 에서 제목 조각. 하이픈은 띄어쓰기로 바꾼다. 조각이 없으면 null 이다. */
private fun notionTitleFragment(url: String): String? {
    val lastSegment = UriComponentsBuilder.fromUriString(url).build().pathSegments.lastOrNull() ?: return null
    return UriUtils.decode(lastSegment, Charsets.UTF_8)
        .replace(NOTION_PAGE_ID_SUFFIX, "")
        .replace('-', ' ')
        .trim()
        .ifBlank { null }
}

private val NOTION_PAGE_ID_SUFFIX = Regex("-?[0-9a-f]{32}$")

/** robots.txt 가 없는 것과 같은 결과(모두 허용). RFC 9309 는 리다이렉트를 5번 넘게 따라가도 못 받으면 이렇게 봐도 된다고 한다. */
private val ROBOTS_UNAVAILABLE: BaseRobotRules = SimpleRobotRules(SimpleRobotRules.RobotRulesMode.ALLOW_ALL)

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

/** 한 링크에서 따라가는 리다이렉트 수. 단축 주소 → https → 최종 주소처럼 이어져도 이 안에 든다. */
private const val MAX_REDIRECTS = 5

/**
 * 새 주소로 넘기는 응답(301·302·303·307·308)이면 그 Location. 304·305 같은 다른 3xx 이거나 Location 이 없거나 비었으면 null 이다.
 * 빈 Location 은 지금 주소로 풀려 같은 요청을 되풀이하므로 없는 것으로 본다.
 */
private fun ClientHttpResponse.redirectLocation(): String? = headers.getFirst(HttpHeaders.LOCATION)
    ?.takeIf { it.isNotBlank() && statusCode.value() in REDIRECT_STATUS_CODES }

private val REDIRECT_STATUS_CODES = setOf(301, 302, 303, 307, 308)

/**
 * 넘겨받은 Location 을 이 주소 기준으로 푼다. 주소로 읽히지 않으면 null 이다.
 * JDK 의 [URI.resolve] 는 쿼리만 바꾸는 주소(`?page=2`)에서 경로를 잃어서 Apache 것을 쓴다. Apache 것은 이 경우와 빈 주소만 직접 풀고
 * 나머지는 JDK 에 맡긴다. 그래서 루트를 넘는 `..` 는 지우지 않는다(RFC 3986 과 다르다).
 * 기준 주소의 조각(`#`)은 떼고 푼다. 남겨 두면 Apache 가 `?page=2` 를 조각 뒤에 붙여 쿼리가 사라진다.
 */
private fun URI.resolveLocation(location: String): URI? = try {
    val base = URI.create(toString().substringBefore('#'))
    URIUtils.resolve(base, percentEncodeForUri(location.redecodedAsUtf8()))
} catch (_: IllegalArgumentException) {
    null
}

/**
 * Apache 는 헤더 바이트를 한 바이트에 한 글자(ISO-8859-1)로 읽는다. UTF-8 로 보낸 한글은 깨진 글자가 되므로 바이트를 UTF-8 로 다시 읽는다.
 * UTF-8 로 읽히지 않거나 ISO-8859-1 밖의 글자가 있으면 그대로 둔다.
 */
private fun String.redecodedAsUtf8(): String {
    if (none { it.code >= 0x80 } || any { it.code > 0xFF }) return this
    return try {
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(toByteArray(Charsets.ISO_8859_1))).toString()
    } catch (_: CharacterCodingException) {
        this
    }
}

/**
 * 주소에 그대로 쓸 수 없는 글자를 UTF-8 바이트의 퍼센트 인코딩(`%ED%83%9C`, `%20`)으로 바꾼다. 브라우저가 Location 을 따라갈 때와 같다.
 * ASCII 밖의 글자, 제어 문자·공백, [URI_UNSAFE_ASCII], 뒤에 16진수 두 자리가 오지 않는 `%` 가 대상이다.
 */
private fun percentEncodeForUri(text: String): String {
    val bytes = text.toByteArray(Charsets.UTF_8)
    fun isHexAt(index: Int) = index < bytes.size && bytes[index].toInt().toChar().isHexDigitAscii()
    return buildString {
        for ((index, byte) in bytes.withIndex()) {
            val char = byte.toInt().toChar()
            val keep = byte in 0x21..0x7E &&
                char !in URI_UNSAFE_ASCII &&
                (char != '%' || isHexAt(index + 1) && isHexAt(index + 2))
            if (keep) append(char) else append("%%%02X".format(byte.toInt() and 0xFF))
        }
    }
}

private fun Char.isHexDigitAscii() = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

/** 브라우저가 Location 에서 인코딩하는 ASCII 글자. `#`·`?`·`/` 처럼 주소의 구분자는 그대로 둔다. */
private const val URI_UNSAFE_ASCII = "\"<>\\^`{|}"

/** 그 호스트의 robots.txt 주소. 같은 호스트를 대소문자·끝의 점·기본 포트 생략으로 다르게 적어도 같은 주소가 된다. */
private fun robotsUrlOf(uri: URI): URI {
    val scheme = uri.scheme.lowercase()
    val defaultPort = if (scheme == "https") 443 else 80
    val port = if (uri.port == defaultPort) -1 else uri.port
    return URI(scheme, null, uri.host.lowercase().removeSuffix("."), port, "/robots.txt", null, null)
}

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

private class CachedRobots(val rules: BaseRobotRules, val fetchedAt: Instant)

/** robots.txt 를 다시 받는 간격. RFC 9309 는 24시간보다 오래 두지 말라고 한다. */
private val ROBOTS_TTL: Duration = Duration.ofHours(24)

/** 기억하는 호스트 수의 상한. 회원이 저장하는 호스트가 끝없이 늘어도 메모리를 다 쓰지 않게 한다. */
private const val ROBOTS_CACHE_SIZE = 1_000

/** Crawl-delay 상한을 두지 않는다. 링크 하나에 페이지를 한 번만 받으므로, 상한을 넘은 사이트를 모두 금지로 볼 이유가 없다. */
private val ROBOTS_PARSER = SimpleRobotRulesParser().apply { setMaxCrawlDelay(Long.MAX_VALUE) }

/** robots.txt 를 읽는 상한. RFC 9309 는 500KiB 까지는 해석하라고 하고, 넘는 부분은 무시해도 된다고 한다. */
private const val ROBOTS_MAX_BYTES = 500 * 1024

/**
 * robots.txt 를 앞 [ROBOTS_MAX_BYTES] 까지만 읽는다. 잘렸으면 마지막 줄은 중간에서 끊겼을 수 있어 버린다.
 * 끊긴 `Disallow: /pri` 가 실제 규칙(`/private`)보다 넓게 막는 일을 막는다. 줄 끝은 RFC 9309 대로 CR·LF 둘 다 본다.
 */
private fun InputStream.readRobotsTxt(): ByteArray {
    val bytes = readNBytes(ROBOTS_MAX_BYTES + 1)
    if (bytes.size <= ROBOTS_MAX_BYTES) return bytes
    val lastLineEnd = (ROBOTS_MAX_BYTES - 1 downTo 0).firstOrNull { bytes[it] == LF || bytes[it] == CR } ?: -1
    return bytes.copyOf(lastLineEnd + 1)
}

private const val LF = '\n'.code.toByte()
private const val CR = '\r'.code.toByte()

/** 연결 직전에 해석한 IP 가 서버 안쪽을 가리키면 연결하지 않는다. 리다이렉트된 주소와 다시 해석한 DNS 도 여기를 지난다. */
private class PublicAddressOnly(private val delegate: DnsResolver, private val allowLoopback: Boolean) : DnsResolver {
    override fun resolve(host: String): Array<InetAddress> {
        val addresses = delegate.resolve(host)
        val blocked = addresses.filter { it.isInternal() && !(allowLoopback && it.isLoopbackAddress) }
        if (blocked.isNotEmpty()) throw UnsafeAddressException(host)
        return addresses
    }

    override fun resolveCanonicalHostname(host: String): String = delegate.resolveCanonicalHostname(host)
}

/**
 * 서버 안쪽을 가리키는 IP 인지. 루프백, 사설망, 링크로컬(클라우드 메타데이터 169.254.169.254 포함), 0.0.0.0/8, 멀티캐스트,
 * CGNAT(100.64.0.0/10), 특수 용도 IPv4(192.0.0.0/24, 198.18.0.0/15, 240.0.0.0/4 와 브로드캐스트), IPv6 ULA(fc00::/7)다.
 * IPv4 를 그대로 품는 IPv6(IPv4-mapped, IPv4-translated, NAT64 `64:ff9b::/96`)는 안의 IPv4 로 검사한다.
 * NAT64 는 IPv6 전용 망의 DNS64 가 IPv4 전용 사이트에 주는 주소라 공인 IPv4 면 받는다.
 * 그 밖에 IPv4 를 품는 IPv6(NAT64 지역용, 6to4, Teredo, IPv4-compatible)는 통째로 막는다.
 */
private fun InetAddress.isInternal(): Boolean {
    if (isAnyLocalAddress ||
        isLoopbackAddress ||
        isLinkLocalAddress ||
        isSiteLocalAddress ||
        isMulticastAddress
    ) {
        return true
    }
    val bytes = address.map { it.toInt() and 0xFF }
    return when {
        this is Inet4Address -> bytes[0] == 0 ||
            bytes[0] >= 240 ||
            (bytes[0] == 100 && bytes[1] in 64..127) ||
            (bytes[0] == 198 && bytes[1] in 18..19) ||
            (bytes[0] == 192 && bytes[1] == 0 && bytes[2] == 0)
        // JDK 는 mapped 를 문자열에서 만들 때만 IPv4 로 바꾼다. 바이트나 다른 해석기에서 온 주소는 IPv6 객체 그대로다.
        IPV6_WRAPPING_IPV4.any { prefix -> bytes.startsWith(prefix) } ->
            InetAddress.getByAddress(address.copyOfRange(12, 16)).isInternal()
        bytes[0] and 0xFE == 0xFC -> true
        else -> IPV6_EMBEDDING_IPV4.any { prefix -> bytes.startsWith(prefix) }
    }
}

private fun List<Int>.startsWith(prefix: List<Int>): Boolean = prefix.indices.all { this[it] == prefix[it] }

/** 뒤 4바이트에 IPv4 를 그대로 품는 IPv6 대역의 앞 12바이트. IPv4-mapped(::ffff:0:0/96), IPv4-translated(::ffff:0:0:0/96), NAT64(64:ff9b::/96). */
private val IPV6_WRAPPING_IPV4 = listOf(
    List(10) { 0 } + listOf(0xFF, 0xFF),
    List(8) { 0 } + listOf(0xFF, 0xFF, 0, 0),
    listOf(0x00, 0x64, 0xFF, 0x9B) + List(8) { 0 },
)

/**
 * 통째로 막는, IPv4 를 품는 IPv6 대역의 앞 바이트. NAT64 의 나머지(64:ff9b::/32, 지역용 `64:ff9b:1::/48` 포함. `/96` 은 위에서 안의 IPv4 로 본다),
 * 6to4(2002::/16), Teredo(2001::/32), IPv4-compatible(::/96, `::` 와 `::1` 은 위에서 걸린다).
 */
private val IPV6_EMBEDDING_IPV4 = listOf(
    listOf(0x00, 0x64, 0xFF, 0x9B),
    listOf(0x20, 0x02),
    listOf(0x20, 0x01, 0x00, 0x00),
    List(12) { 0 },
)

/** 요청하면 안 되는 주소. 해석기가 던질 수 있는 [UnknownHostException] 으로 둔다. */
private class UnsafeAddressException(host: String) : UnknownHostException("요청하지 않는 주소: $host")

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

/** 웹 페이지 요청의 응답. 받은 페이지이거나 다른 주소로 넘기는 응답이다. */
private sealed interface WebResponse

/** robots.txt 요청의 응답. 해석한 규칙이거나 다른 주소로 넘기는 응답이다. */
private sealed interface RobotsResponse

private class RobotsRules(val rules: BaseRobotRules) : RobotsResponse

/** 다른 주소로 넘기는 응답(3xx)의 Location 값. 상대 주소일 수 있다. */
private class Redirect(val location: String) :
    WebResponse,
    RobotsResponse

/**
 * 요청을 보내 [read] 로 응답을 읽고, 어느 분기(리다이렉트·오류·HTML 아님·앞부분만 읽음)로 끝나든 남은 본문은 받지 않고 연결을 버린다.
 * 응답을 닫을 때 Spring 은 연결을 다시 쓰려고 남은 본문을 끝까지 읽는다(`HttpComponentsClientHttpResponse.close`).
 * 큰 본문이면 그동안 전체 시간 상한을 다 쓰고, 상태 코드로 정했어야 할 결과가 '받을 수 없음'으로 바뀐다.
 * [read] 가 받는 본문은 Content-Encoding 대로 푼 것이고, 읽을 때 처음 연다.
 */
private fun <T> RestClient.RequestHeadersSpec<*>.exchangeThenDiscard(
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

/**
 * Content-Type 이 HTML(`text/html`, `application/xhtml+xml`)이거나 없는지. 없으면 브라우저처럼 HTML 로 읽어 본다.
 * charset 등 매개변수는 보지 않는다(모르는 charset 이어도 HTML 이다).
 */
private fun String?.isHtmlOrUnknown(): Boolean =
    isNullOrBlank() || substringBefore(';').trim().lowercase() in HTML_MEDIA_TYPES

private val HTML_MEDIA_TYPES = setOf("text/html", "application/xhtml+xml")

/** 변환하지 않은 웹 페이지 응답. */
private class RawPage(private val contentType: String?, val body: ByteArray) : WebResponse {
    /** 헤더의 문자 인코딩. 없거나 모르는 값이면 null 로 두어 jsoup 이 페이지의 meta charset 으로 정하게 한다. */
    fun charset(): String? = try {
        contentType?.let { MediaType.parseMediaType(it).charset?.name() }
    } catch (_: InvalidMediaTypeException) {
        null
    }
}

/** 본문 글자. 본문이 아닌 영역(#47 방식)을 빼고 남은 글자를 공백 하나로 이어 붙인다. */
private fun Document.bodyText(): String? {
    val body = body().clone()
    body.select(NON_CONTENT_TAGS).remove()
    return body.text().ifBlank { null }
}

private const val NON_CONTENT_TAGS = "script, style, noscript, svg, nav, footer, header, form"

/**
 * 페이지가 JSON-LD 최상위 타입(`@graph` 항목 포함)으로 블로그 글이나 블로그(`BlogPosting`, `Blog`)라고 밝혔는지.
 * 안쪽 객체(작성자 등)의 타입은 보지 않는다. RSS·generator·og:type 은 뉴스에도 있어 쓰지 않는다.
 */
private fun Document.declaresBlog(): Boolean = select("script[type=application/ld+json]").any { script ->
    jsonLdTopLevelTypes(script.data()).any { it in BLOG_JSON_LD_TYPES }
}

/** JSON-LD 최상위 항목들의 `@type` 이름. `http://schema.org/BlogPosting` 같은 전체 주소는 끝의 이름만 쓴다. 읽지 못하면 비어 있다. */
private fun jsonLdTopLevelTypes(json: String): List<String> {
    val root = try {
        LENIENT_JSON.readTree(json.withoutHtmlWrapper())
    } catch (_: JacksonException) {
        return emptyList()
    }
    val items = root.asNodes()
    return (items + items.flatMap { it.path("@graph").asNodes() })
        .flatMap { it.path("@type").asNodes() }
        .filter { it.isString }
        .map { it.stringValue().substringAfterLast('/').substringAfterLast(':') }
}

/** 배열이면 그 항목들, 값이 없으면 빈 목록, 그 밖에는 자기 하나다. JSON-LD 는 항목이 하나면 배열 없이 쓸 수 있다. */
private fun JsonNode.asNodes(): List<JsonNode> = when {
    isArray -> toList()
    isMissingNode || isNull -> emptyList()
    else -> listOf(this)
}

/** 앞뒤의 HTML 주석 표시(`<!--`, `-->`)를 떼고, CDATA 표시(`<![CDATA[`, `]]>`)는 어디에 있든 지운다. 그 표시를 감싼 `/* */` 는 주석 허용으로 읽는다. */
private fun String.withoutHtmlWrapper(): String =
    trim().removePrefix("<!--").removeSuffix("-->").replace("<![CDATA[", "").replace("]]>", "")

/** 실제 페이지의 JSON-LD 는 엄격한 JSON 이 아닐 때가 많다. 문자열 안 줄바꿈, 끝의 쉼표, 주석을 받아 주고, 첫 값 뒤에 남은 글자(`;` 등)는 읽지 않는다. */
private val LENIENT_JSON: JsonMapper = JsonMapper.builder()
    .enable(
        JsonReadFeature.ALLOW_UNESCAPED_CONTROL_CHARS,
        JsonReadFeature.ALLOW_TRAILING_COMMA,
        JsonReadFeature.ALLOW_JAVA_COMMENTS,
    )
    .disable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
    .build()

private val BLOG_JSON_LD_TYPES = setOf("BlogPosting", "Blog")

/** `<meta {attribute}="{value}" content="…">` 의 content. 없거나 비어 있으면 null 이다. */
private fun Document.meta(attribute: String, value: String): String? =
    selectFirst("meta[$attribute=$value]")?.attr("content")?.ifBlank { null }

/**
 * 블로그 주소에 든 계정. 네이버 블로그 `/{blogId}/{logNo}`, 벨로그 `/@{아이디}/…`, 티스토리 `{하위 도메인}.tistory.com` 이다.
 * 그 밖의 주소면 null 이다. 페이지에 meta author 가 없을 때 작성자로 쓴다.
 */
private fun accountInUrl(url: String): String? {
    val uri = UriComponentsBuilder.fromUriString(url).build()
    val host = uri.host?.lowercase()?.removeSuffix(".") ?: return null
    val first = uri.pathSegments.firstOrNull()
    return when {
        host == LinkSites.NAVER_BLOG_HOST || host == LinkSites.NAVER_BLOG_MOBILE_HOST ->
            first?.takeIf { uri.pathSegments.size == 2 && LinkSites.NAVER_BLOG_ID.matches(it) }
        host == LinkSites.VELOG_HOST -> first?.takeIf { it.startsWith("@") }?.removePrefix("@")?.ifBlank { null }
        host.endsWith(TISTORY_SUFFIX) -> host.removeSuffix(TISTORY_SUFFIX).takeIf { '.' !in it && it != "www" }
        else -> null
    }
}

private const val TISTORY_SUFFIX = ".${LinkSites.TISTORY_HOST}"

private val WEB_SCHEMES = setOf("http", "https")

/** 생략한 포트(-1)는 스킴의 기본 포트다. */
private val WEB_PORTS = setOf(-1, 80, 443)

@JsonIgnoreProperties(ignoreUnknown = true)
private data class YouTubeOembed(
    val title: String?,
    @JsonProperty("author_name") val authorName: String?,
    @JsonProperty("thumbnail_url") val thumbnailUrl: String?,
)
