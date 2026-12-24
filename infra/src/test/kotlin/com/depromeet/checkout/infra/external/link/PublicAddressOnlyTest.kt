package com.depromeet.checkout.infra.external.link

import org.junit.jupiter.api.Test
import java.net.Inet6Address
import java.net.InetAddress
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** 내부 주소 판정. 막는 대역마다 경계의 바로 안과 바로 밖을 본다. 수집기를 거친 차단은 [HttpLinkContentFetcherTest] 가 본다. */
class PublicAddressOnlyTest {
    @Test
    fun `내부 · 특수 용도 IPv4 대역은 처음과 끝 주소까지 막는다`() {
        assertInternal(
            expected = true,
            // 0/8, 10/8, CGNAT 100.64/10, 127/8, 링크로컬 169.254/16, 172.16/12
            "0.0.0.0", "0.255.255.255", "10.0.0.0", "10.255.255.255", "100.64.0.0", "100.127.255.255",
            "127.0.0.0", "127.255.255.255", "169.254.0.0", "169.254.255.255", "172.16.0.0", "172.31.255.255",
            // 192.0.0/24, 192.168/16, 198.18/15, 멀티캐스트 224/4, 예약 240/4
            "192.0.0.0", "192.0.0.255", "192.168.0.0", "192.168.255.255", "198.18.0.0", "198.19.255.255",
            "224.0.0.0", "239.255.255.255", "240.0.0.0", "255.255.255.255",
        )
    }

    @Test
    fun `막는 IPv4 대역의 바로 밖 주소는 막지 않는다`() {
        assertInternal(
            expected = false,
            "1.0.0.0", "9.255.255.255", "11.0.0.0", "100.63.255.255", "100.128.0.0", "126.255.255.255", "128.0.0.0",
            "169.253.255.255", "169.255.0.0", "172.15.255.255", "172.32.0.0", "191.255.255.255", "192.0.1.0",
            "192.167.255.255", "192.169.0.0", "198.17.255.255", "198.20.0.0", "223.255.255.255",
        )
    }

    @Test
    fun `내부 IPv6 와 IPv4 를 품어 통째로 막는 IPv6 대역은 막는다`() {
        assertInternal(
            expected = true,
            // 미지정, 루프백, ULA fc00::/7, 링크로컬 fe80::/10, 옛 사이트로컬 fec0::/10, 멀티캐스트 ff00::/8
            "::", "::1", "fc00::", "fdff:ffff::1", "fe80::", "febf::1", "fec0::1", "ff00::", "ff02::1",
            // 안의 IPv4 가 공인(8.8.8.8)이어도 막는 대역: NAT64 지역용, 6to4, Teredo, IPv4-compatible
            "64:ff9b:1::808:808", "2002:808:808::1", "2001:0:808:808::1", "::8.8.8.8",
        )
    }

    @Test
    fun `공인 IPv6 와 막는 대역의 바로 밖 주소는 막지 않는다`() {
        assertInternal(
            expected = false,
            "2606:4700:4700::1111",
            // ULA, 링크로컬, Teredo, 6to4, NAT64, IPv4-compatible 의 바로 앞뒤
            "fbff::1", "fe00::1", "fe7f::1", "2000:ffff::1", "2001:1::1", "2001:ffff::1", "2003::1",
            "64:ff9a::1", "64:ff9c::1", "::1:0:0",
        )
    }

    @Test
    fun `IPv4 를 그대로 품는 IPv6 는 안의 IPv4 로 판정한다`() {
        // IPv4-mapped 는 문자열로 만들면 JDK 가 IPv4 로 바꿔 바이트로 만든다.
        val prefixes = mapOf(
            "IPv4-mapped" to ByteArray(10) + byteArrayOf(-1, -1),
            "IPv4-translated" to ByteArray(8) + byteArrayOf(-1, -1, 0, 0),
            "NAT64" to byteArrayOf(0x00, 0x64, 0xFF.toByte(), 0x9B.toByte()) + ByteArray(8),
        )

        for ((name, prefix) in prefixes) {
            assertEquals(false, wrapped(prefix, "8.8.8.8").isInternal(), "$name 공인")
            assertEquals(true, wrapped(prefix, "169.254.169.254").isInternal(), "$name 메타데이터")
            assertEquals(true, wrapped(prefix, "100.64.0.1").isInternal(), "$name CGNAT")
        }
    }

    @Test
    fun `해석한 주소 중 하나라도 내부면 거절하고 모두 공인이면 그대로 준다`() {
        val public = InetAddress.getByName("203.0.113.10")
        val dns = FakeDnsResolver().apply {
            register("public.example", public)
            register("mixed.example", public, InetAddress.getByName("10.0.0.5"))
        }
        val resolver = PublicAddressOnly(dns, allowLoopback = false)

        assertContentEquals(arrayOf(public), resolver.resolve("public.example"))
        assertFailsWith<UnsafeAddressException> { resolver.resolve("mixed.example") }
    }

    @Test
    fun `루프백을 허용해도 루프백만 받고 다른 내부 주소는 막는다`() {
        val dns = FakeDnsResolver().apply {
            register("loopback.example", InetAddress.getByName("127.0.0.1"))
            register("private.example", InetAddress.getByName("10.0.0.5"))
        }

        assertEquals(1, PublicAddressOnly(dns, allowLoopback = true).resolve("loopback.example").size)
        assertFailsWith<UnsafeAddressException> {
            PublicAddressOnly(dns, allowLoopback = true).resolve("private.example")
        }
        assertFailsWith<UnsafeAddressException> {
            PublicAddressOnly(dns, allowLoopback = false).resolve("loopback.example")
        }
    }

    private fun assertInternal(expected: Boolean, vararg ips: String) {
        for (ip in ips) assertEquals(expected, InetAddress.getByName(ip).isInternal(), ip)
    }

    private fun wrapped(prefix: ByteArray, ipv4: String): InetAddress =
        Inet6Address.getByAddress(null, prefix + InetAddress.getByName(ipv4).address, -1)
}
