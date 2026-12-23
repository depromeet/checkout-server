package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.link.Platform
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class OriginalUrlTest {
    @Test
    fun `시작 시점이 있는 유튜브 영상은 쿼리가 없는 주소에 시작 시점을 붙인다`() {
        val url = OriginalUrl.withStart("https://youtu.be/abc", Platform.YOUTUBE, 90)

        assertEquals("https://youtu.be/abc?t=90", url)
    }

    @Test
    fun `시작 시점이 있는 유튜브 영상은 쿼리가 있는 주소에 시작 시점을 이어 붙인다`() {
        val url = OriginalUrl.withStart("https://www.youtube.com/watch?v=abc", Platform.YOUTUBE, 90)

        assertEquals("https://www.youtube.com/watch?v=abc&t=90", url)
    }

    @Test
    fun `주소에 프래그먼트가 있으면 시작 시점을 프래그먼트 앞에 붙인다`() {
        val url = OriginalUrl.withStart("https://www.youtube.com/watch?v=abc#comments", Platform.YOUTUBE, 90)

        assertEquals("https://www.youtube.com/watch?v=abc&t=90#comments", url)
    }

    @Test
    fun `프래그먼트에만 있는 t 는 시작 시점으로 보지 않는다`() {
        val url = OriginalUrl.withStart("https://youtu.be/abc#?t=30", Platform.YOUTUBE, 90)

        assertEquals("https://youtu.be/abc?t=90#?t=30", url)
    }

    @Test
    fun `주소에 이미 시작 시점이 있으면 그대로 둔다`() {
        val url = OriginalUrl.withStart("https://www.youtube.com/watch?v=abc&t=30", Platform.YOUTUBE, 90)

        assertEquals("https://www.youtube.com/watch?v=abc&t=30", url)
    }

    @Test
    fun `시작 시점이 없으면 그대로 둔다`() {
        val url = OriginalUrl.withStart("https://youtu.be/abc", Platform.YOUTUBE, null)

        assertEquals("https://youtu.be/abc", url)
    }

    @Test
    fun `유튜브가 아니면 시작 시점이 있어도 그대로 둔다`() {
        val url = OriginalUrl.withStart("https://blog.example.com/1", Platform.BLOG, 90)

        assertEquals("https://blog.example.com/1", url)
    }
}
