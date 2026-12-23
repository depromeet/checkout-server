package com.depromeet.checkout.infra.external.link

import com.depromeet.checkout.core.link.LinkSites
import org.apache.hc.client5.http.utils.URIUtils
import org.springframework.http.HttpHeaders
import org.springframework.http.client.ClientHttpResponse
import org.springframework.web.util.UriComponentsBuilder
import org.springframework.web.util.UriUtils
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException

/**
 * http·https 이고 포트가 80·443(생략 포함)이며 사용자 정보(`user:pw@`)가 없는 주소만 받는다. 가짜 서버 테스트는 그 서버의 포트도 받는다.
 * 호스트를 읽지 못한 주소(`a_b.example:8080` 처럼 `_` 가 든 호스트)는 JDK 가 포트·사용자 정보를 비워 두지만 Apache 는 그대로 연결하므로 받지 않는다.
 */
internal fun URI.isAllowedForm(localServerPorts: Set<Int>): Boolean = host != null &&
    scheme?.lowercase() in WEB_SCHEMES &&
    rawUserInfo == null &&
    (port in WEB_PORTS || port in localServerPorts)

internal fun String.isWebUrl(): Boolean = WEB_SCHEMES.any { startsWith("$it://", ignoreCase = true) }

private val WEB_SCHEMES = setOf("http", "https")

/** 생략한 포트(-1)는 스킴의 기본 포트다. */
private val WEB_PORTS = setOf(-1, 80, 443)

/**
 * 새 주소로 넘기는 응답(301·302·303·307·308)이면 그 Location. 304·305 같은 다른 3xx 이거나 Location 이 없거나 비었으면 null 이다.
 * 빈 Location 은 지금 주소로 풀려 같은 요청을 되풀이하므로 없는 것으로 본다.
 */
internal fun ClientHttpResponse.redirectLocation(): String? = headers.getFirst(HttpHeaders.LOCATION)
    ?.takeIf { it.isNotBlank() && statusCode.value() in REDIRECT_STATUS_CODES }

private val REDIRECT_STATUS_CODES = setOf(301, 302, 303, 307, 308)

/**
 * 넘겨받은 Location 을 이 주소 기준으로 푼다. 주소로 읽히지 않으면 null 이다.
 * JDK 의 [URI.resolve] 는 쿼리만 바꾸는 주소(`?page=2`)에서 경로를 잃어서 Apache 것을 쓴다. Apache 것은 이 경우와 빈 주소만 직접 풀고
 * 나머지는 JDK 에 맡긴다. 그래서 루트를 넘는 `..` 는 지우지 않는다(RFC 3986 과 다르다).
 * 기준 주소의 조각(`#`)은 떼고 푼다. 남겨 두면 Apache 가 `?page=2` 를 조각 뒤에 붙여 쿼리가 사라진다.
 */
internal fun URI.resolveLocation(location: String): URI? = try {
    val base = URI.create(toString().substringBefore('#'))
    URIUtils.resolve(base, percentEncodeForUri(location.redecodedAsUtf8()))
} catch (_: IllegalArgumentException) {
    null
}

/**
 * Apache 는 헤더 바이트를 한 바이트에 한 글자(ISO-8859-1)로 읽는다. UTF-8 로 보낸 한글은 깨진 글자가 되므로 바이트를 UTF-8 로 다시 읽는다.
 * UTF-8 로 읽히지 않거나 ISO-8859-1 밖의 글자가 있으면 그대로 둔다.
 */
internal fun String.redecodedAsUtf8(): String {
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
internal fun percentEncodeForUri(text: String): String {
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

/** 노션 주소 끝의 `{제목}-{페이지 ID 32자}` 에서 제목 조각. 하이픈은 띄어쓰기로 바꾼다. 조각이 없으면 null 이다. */
internal fun notionTitleFragment(url: String): String? {
    val lastSegment = UriComponentsBuilder.fromUriString(url).build().pathSegments.lastOrNull() ?: return null
    return UriUtils.decode(lastSegment, Charsets.UTF_8)
        .replace(NOTION_PAGE_ID_SUFFIX, "")
        .replace('-', ' ')
        .trim()
        .ifBlank { null }
}

private val NOTION_PAGE_ID_SUFFIX = Regex("-?[0-9a-f]{32}$")

/**
 * 블로그 주소에 든 계정. 네이버 블로그 `/{blogId}/{logNo}`, 벨로그 `/@{아이디}/…`, 티스토리 `{하위 도메인}.tistory.com` 이다.
 * 그 밖의 주소면 null 이다. 페이지에 meta author 가 없을 때 작성자로 쓴다.
 */
internal fun accountInUrl(url: String): String? {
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
