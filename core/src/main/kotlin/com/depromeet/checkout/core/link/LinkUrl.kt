package com.depromeet.checkout.core.link

import java.net.IDN

/**
 * 주소를 스킴 · 호스트 · 포트 · 경로 · 쿼리 · 프래그먼트로 나눈다. 값은 디코딩하지 않고 들어온 그대로 둔다.
 * 사용자가 넣은 주소는 인코딩되지 않은 글자(한글 경로 등)가 섞여 있어 `java.net.URI` 대신 느슨하게 읽는다.
 */
class LinkUrl private constructor(
    /** 소문자. */
    val scheme: String,
    val userInfo: String?,
    /** 소문자이고 끝의 점(`a.com.`)을 뗐다. 라틴 문자가 아닌 도메인은 퓨니코드(`xn--`)다. IPv6 는 대괄호를 뺀 값이다. */
    val host: String,
    /** 없으면 -1. */
    val port: Int,
    /** 경로. 없으면 빈 문자열이다. */
    val path: String,
    /** `?` 뒤. 없으면 null 이다. */
    val query: String?,
    /** `#` 뒤. 없으면 null 이다. */
    val fragment: String?,
) {
    /** 빈 조각을 뺀 경로 조각. */
    val pathSegments: List<String> get() = path.split('/').filter { it.isNotEmpty() }

    /** 쿼리의 이름 · 값. 순서를 지키고, `=` 가 없으면 값은 null 이다. */
    val queryParams: List<Pair<String, String?>>
        get() = query.orEmpty().split('&').filter { it.isNotEmpty() }.map {
            val i = it.indexOf('=')
            if (i < 0) it to null else it.substring(0, i) to it.substring(i + 1)
        }

    fun firstQuery(name: String): String? = queryParams.firstOrNull { it.first == name }?.second

    /** 호스트가 IP 주소(IPv4 · IPv6)인지. */
    val isIpAddress: Boolean get() = ':' in host || IPV4.matches(host)

    companion object {
        private val PARTS =
            Regex(
                """^([A-Za-z][A-Za-z0-9+.\-]*)://([^/?#]*)([^?#]*)(?:\?([^#]*))?(?:#(.*))?$""",
                RegexOption.DOT_MATCHES_ALL,
            )
        private val PORT = Regex("[0-9]{1,5}")
        private val IPV4 = Regex("""[0-9]{1,3}(\.[0-9]{1,3}){3}""")

        /** 도메인 · IPv4 호스트에 쓸 수 있는 문자. `_` 는 실제 하위 도메인에 쓰이는 경우가 있어 받는다. */
        private val NAME_HOST = Regex("""[a-z0-9._-]+""")

        /** 대괄호 안 IPv6 호스트에 쓸 수 있는 문자. */
        private val IPV6_HOST = Regex("""[0-9a-f:.]+""")

        /** 호스트를 읽을 수 없으면(빈 호스트, 닫히지 않은 `[`, 잘못된 포트, 호스트에 쓸 수 없는 문자 등) null 이다. */
        fun parse(url: String): LinkUrl? {
            val m = PARTS.matchEntire(url) ?: return null
            val (scheme, authority, path) = m.destructured
            val userInfo = authority.substringBeforeLast('@', "").takeIf { '@' in authority }
            val hostPort = authority.substringAfterLast('@')
            val (rawHost, rawPort) = if (hostPort.startsWith('[')) {
                val end = hostPort.indexOf(']')
                if (end < 0) return null
                hostPort.substring(1, end) to
                    hostPort.substring(end + 1).removePrefix(":").takeIf { end + 1 < hostPort.length }
            } else {
                hostPort.substringBefore(':') to hostPort.substringAfter(':', "").takeIf { ':' in hostPort }
            }
            if (rawPort != null && !PORT.matches(rawPort)) return null
            val host = asciiHost(rawHost.lowercase().removeSuffix(".")) ?: return null
            val bracketed = hostPort.startsWith('[')
            if (!(if (bracketed) IPV6_HOST else NAME_HOST).matches(host)) return null
            return LinkUrl(
                scheme = scheme.lowercase(),
                userInfo = userInfo,
                host = host,
                port = rawPort?.toInt() ?: -1,
                path = path,
                query = m.groups[4]?.value,
                fragment = m.groups[5]?.value,
            )
        }

        private fun asciiHost(host: String): String? = if (host.all { it.code < 0x80 }) {
            host
        } else {
            try {
                IDN.toASCII(host, IDN.ALLOW_UNASSIGNED).lowercase()
            } catch (_: IllegalArgumentException) {
                null
            }
        }
    }
}
