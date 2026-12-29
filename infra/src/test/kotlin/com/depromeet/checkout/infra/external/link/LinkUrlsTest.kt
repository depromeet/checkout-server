package com.depromeet.checkout.infra.external.link

import org.junit.jupiter.api.Test
import java.net.URI
import kotlin.test.assertEquals

/** 주소 형태 검사와 주소 풀기. */
class LinkUrlsTest {
    @Test
    fun `http · https 이고 80 · 443 포트이며 사용자 정보가 없는 주소만 받는다`() {
        val cases = mapOf(
            "http://blog.example/post" to true,
            "HTTPS://blog.example" to true,
            "http://blog.example:80/" to true,
            "https://blog.example:443/" to true,
            "http://blog.example:81/" to false,
            "http://blog.example:8080/" to false,
            "http://user@blog.example/" to false,
            "http://user:pw@blog.example/" to false,
            "ftp://blog.example/" to false,
            "file:///etc/passwd" to false,
            "/post" to false,
            // `_` 가 든 호스트는 JDK 가 호스트를 비워 둔다.
            "http://a_b.example/" to false,
        )

        for ((url, allowed) in cases) assertEquals(allowed, URI.create(url).isAllowedForm(emptySet()), url)
    }

    @Test
    fun `가짜 서버 포트는 그 포트만 더 받는다`() {
        assertEquals(true, URI.create("http://blog.example:8080/").isAllowedForm(setOf(8080)))
        assertEquals(false, URI.create("http://blog.example:8081/").isAllowedForm(setOf(8080)))
        assertEquals(false, URI.create("http://user@blog.example:8080/").isAllowedForm(setOf(8080)))
    }

    @Test
    fun `넘겨받은 주소를 지금 주소 기준으로 풀고 읽히지 않으면 null 이다`() {
        val cases = mapOf(
            "https://other.example/x" to "https://other.example/x",
            "//other.example/x" to "https://other.example/x",
            "/b" to "https://blog.example/b",
            "b" to "https://blog.example/dir/b",
            "?page=2" to "https://blog.example/dir/post?page=2",
            "/a b" to "https://blog.example/a%20b",
            "http://[::1/x" to null,
        )

        val base = URI.create("https://blog.example/dir/post?page=1#top")
        for ((location, expected) in cases) {
            assertEquals(expected, base.resolveLocation(location)?.toString(), location)
        }
    }

    @Test
    fun `주소에 쓸 수 없는 글자만 퍼센트 인코딩하고 이미 인코딩한 것은 그대로 둔다`() {
        val cases = mapOf(
            "/태그" to "/%ED%83%9C%EA%B7%B8",
            "/a b|c" to "/a%20b%7Cc",
            "/%ED%83%9C?q=1&r=2#x" to "/%ED%83%9C?q=1&r=2#x",
            "/100%" to "/100%25",
            "/%zz" to "/%25zz",
        )

        for ((text, expected) in cases) assertEquals(expected, percentEncodeForUri(text), text)
    }

    @Test
    fun `한 바이트씩 읽은 헤더의 UTF-8 한글을 되살리고 UTF-8 이 아니면 그대로 둔다`() {
        val garbled = "/태그".toByteArray().toString(Charsets.ISO_8859_1)

        assertEquals("/태그", garbled.redecodedAsUtf8())
        assertEquals("/caf\u00E9", "/caf\u00E9".redecodedAsUtf8())
        assertEquals("/태그", "/태그".redecodedAsUtf8())
        assertEquals("/post", "/post".redecodedAsUtf8())
    }
}
