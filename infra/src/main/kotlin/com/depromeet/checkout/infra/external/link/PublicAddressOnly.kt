package com.depromeet.checkout.infra.external.link

import org.apache.hc.client5.http.DnsResolver
import java.net.Inet4Address
import java.net.InetAddress
import java.net.UnknownHostException

/** 연결 직전에 해석한 IP 가 서버 안쪽을 가리키면 연결하지 않는다. 리다이렉트된 주소와 다시 해석한 DNS 도 여기를 지난다. */
internal class PublicAddressOnly(private val delegate: DnsResolver, private val allowLoopback: Boolean) : DnsResolver {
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
internal fun InetAddress.isInternal(): Boolean {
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
internal class UnsafeAddressException(host: String) : UnknownHostException("요청하지 않는 주소: $host")
