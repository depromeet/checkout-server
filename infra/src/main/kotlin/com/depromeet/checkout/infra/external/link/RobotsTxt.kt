package com.depromeet.checkout.infra.external.link

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.link.LinkError
import crawlercommons.robots.BaseRobotRules
import crawlercommons.robots.SimpleRobotRules
import crawlercommons.robots.SimpleRobotRulesParser
import org.springframework.http.HttpHeaders
import org.springframework.web.client.ResourceAccessException
import org.springframework.web.client.RestClient
import java.io.InputStream
import java.net.URI
import java.time.Clock
import java.time.Duration
import java.time.Instant

/**
 * 호스트마다 robots.txt 를 받아 규칙을 기억한다. 페이지와 같은 [webClient] 로 받아 내부 주소 차단과 연결 · 읽기 제한을 똑같이 거친다.
 * [localServerPorts] 는 [HttpLinkContentFetcher] 와 같다.
 */
internal class RobotsTxt(
    private val webClient: RestClient,
    private val robotName: String,
    private val localServerPorts: Set<Int>,
    private val clock: Clock,
) {
    /** 호스트(스킴·호스트·포트)마다 받은 robots.txt 규칙과 받은 시각. 오래 안 쓴 것부터 [ROBOTS_CACHE_SIZE] 개를 넘으면 버린다. */
    private val robotsCache = object : LinkedHashMap<String, CachedRobots>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedRobots>) = size > ROBOTS_CACHE_SIZE
    }

    /** 그 호스트의 robots.txt 규칙. [ROBOTS_TTL] 동안 다시 받지 않는다. */
    fun rulesFor(uri: URI): BaseRobotRules {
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
                            listOf(robotName),
                        ),
                    )
                    // 호출 한도 초과(429)는 4xx 지만 일시 실패라 아래로 보낸다. 모두 허용으로 두면 막힌 주소도 받게 된다.
                    response.statusCode.is4xxClientError && response.statusCode.value() != 429 ->
                        RobotsRules(ROBOTS_PARSER.failedFetch(response.statusCode.value()))
                    else -> throw AppException(
                        linkErrorOf(response.statusCode),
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
                if (!next.isAllowedForm(localServerPorts)) return ROBOTS_UNAVAILABLE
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
}

/** robots.txt 가 없는 것과 같은 결과(모두 허용). RFC 9309 는 리다이렉트를 5번 넘게 따라가도 못 받으면 이렇게 봐도 된다고 한다. */
private val ROBOTS_UNAVAILABLE: BaseRobotRules = SimpleRobotRules(SimpleRobotRules.RobotRulesMode.ALLOW_ALL)

/** 그 호스트의 robots.txt 주소. 같은 호스트를 대소문자·끝의 점·기본 포트 생략으로 다르게 적어도 같은 주소가 된다. */
internal fun robotsUrlOf(uri: URI): URI {
    val scheme = uri.scheme.lowercase()
    val defaultPort = if (scheme == "https") 443 else 80
    val port = if (uri.port == defaultPort) -1 else uri.port
    return URI(scheme, null, uri.host.lowercase().removeSuffix("."), port, "/robots.txt", null, null)
}

private class CachedRobots(val rules: BaseRobotRules, val fetchedAt: Instant)

/** robots.txt 를 다시 받는 간격. RFC 9309 는 24시간보다 오래 두지 말라고 한다. */
private val ROBOTS_TTL: Duration = Duration.ofHours(24)

/** 기억하는 호스트 수의 상한. 회원이 저장하는 호스트가 끝없이 늘어도 메모리를 다 쓰지 않게 한다. */
private const val ROBOTS_CACHE_SIZE = 1_000

/** Crawl-delay 상한을 두지 않는다. 링크 하나에 페이지를 한 번만 받으므로, 상한을 넘은 사이트를 모두 금지로 볼 이유가 없다. */
private val ROBOTS_PARSER = SimpleRobotRulesParser().apply { setMaxCrawlDelay(Long.MAX_VALUE) }

/** robots.txt 를 읽는 상한. RFC 9309 는 500KiB 까지는 해석하라고 하고, 넘는 부분은 무시해도 된다고 한다. */
internal const val ROBOTS_MAX_BYTES = 500 * 1024

/**
 * robots.txt 를 앞 [ROBOTS_MAX_BYTES] 까지만 읽는다. 잘렸으면 마지막 줄은 중간에서 끊겼을 수 있어 버린다.
 * 끊긴 `Disallow: /pri` 가 실제 규칙(`/private`)보다 넓게 막는 일을 막는다. 줄 끝은 RFC 9309 대로 CR·LF 둘 다 본다.
 */
internal fun InputStream.readRobotsTxt(): ByteArray {
    val bytes = readNBytes(ROBOTS_MAX_BYTES + 1)
    if (bytes.size <= ROBOTS_MAX_BYTES) return bytes
    val lastLineEnd = (ROBOTS_MAX_BYTES - 1 downTo 0).firstOrNull { bytes[it] == LF || bytes[it] == CR } ?: -1
    return bytes.copyOf(lastLineEnd + 1)
}

private const val LF = '\n'.code.toByte()
private const val CR = '\r'.code.toByte()

/** robots.txt 요청의 응답. 해석한 규칙이거나 다른 주소로 넘기는 응답이다. */
internal sealed interface RobotsResponse

private class RobotsRules(val rules: BaseRobotRules) : RobotsResponse
