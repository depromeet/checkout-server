package com.depromeet.checkout.infra.external.link

import org.junit.jupiter.api.Test
import java.net.URI
import kotlin.test.assertEquals

/** robots.txt 의 주소와 읽는 범위. 규칙 적용 · 기억 · 리다이렉트는 [HttpLinkContentFetcherTest] 가 본다. */
class RobotsTxtTest {
    @Test
    fun `같은 호스트는 다르게 적어도 robots_txt 주소가 같고 스킴이나 포트가 다르면 다르다`() {
        val cases = mapOf(
            "https://Blog.Example./post?a=1#x" to "https://blog.example/robots.txt",
            "https://blog.example:443/post" to "https://blog.example/robots.txt",
            "http://blog.example:80/" to "http://blog.example/robots.txt",
            "HTTP://blog.example" to "http://blog.example/robots.txt",
            "http://blog.example:443/" to "http://blog.example:443/robots.txt",
        )

        for ((page, robots) in cases) assertEquals(robots, robotsUrlOf(URI.create(page)).toString(), page)
    }

    @Test
    fun `상한까지는 그대로 읽고 넘으면 끊긴 마지막 줄을 버린다`() {
        val firstLine = "Disallow: /a\n"
        val exact = firstLine + "x".repeat(ROBOTS_MAX_BYTES - firstLine.length)

        assertEquals(exact, read(exact))
        assertEquals(firstLine, read(exact + "x"))
        assertEquals("Disallow: /a\r", read(exact.replace('\n', '\r') + "x"))
        assertEquals("", read("x".repeat(ROBOTS_MAX_BYTES + 1)))
    }

    private fun read(text: String) = text.byteInputStream().readRobotsTxt().decodeToString()
}
