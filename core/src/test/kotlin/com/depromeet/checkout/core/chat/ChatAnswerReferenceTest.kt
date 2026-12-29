package com.depromeet.checkout.core.chat

import com.depromeet.checkout.core.item.ItemSummary
import com.depromeet.checkout.core.item.savedItem
import com.depromeet.checkout.core.link.CollectLevel
import com.depromeet.checkout.core.link.Platform
import org.junit.jupiter.api.Test
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChatAnswerReferenceTest {
    @Test
    fun `지운 저장물은 제목과 주소를 비우고 저장일과 답변에 쓴 여부는 그대로 둔다`() {
        val reference = reference(collectLevel = CollectLevel.LINK_MEMO, deletedAt = SAVED_AT)

        assertTrue(reference.deleted)
        assertNull(reference.title)
        assertNull(reference.originalUrl)
        assertFalse(reference.memoOnly)
        assertEquals(SAVED_AT, reference.savedAt)
        assertTrue(reference.cited)
    }

    @Test
    fun `메모만 있는 저장물은 메모 뱃지를 달고 제목에 메모를 준다`() {
        val reference = reference(collectLevel = CollectLevel.LINK_MEMO, title = null, memo = "릴스 레시피")

        assertTrue(reference.memoOnly)
        assertEquals("릴스 레시피", reference.title)
    }

    @Test
    fun `메모를 지운 링크만 저장물은 메모 뱃지 없이 지금 제목을 준다`() {
        val reference = reference(collectLevel = CollectLevel.LINK_MEMO, title = "인스타그램", memo = null)

        assertFalse(reference.memoOnly)
        assertEquals("인스타그램", reference.title)
    }

    @Test
    fun `제목도 메모도 없는 링크만 저장물은 메모 뱃지 없이 제목을 null 로 주고 주소는 준다`() {
        val url = "https://www.youtube.com/@channel"

        val reference = reference(
            platform = Platform.YOUTUBE,
            collectLevel = CollectLevel.LINK_MEMO,
            title = null,
            memo = null,
            originalUrl = url,
        )

        assertFalse(reference.memoOnly)
        assertNull(reference.title)
        assertEquals(url, reference.originalUrl)
    }

    @Test
    fun `내용을 받은 저장물은 지금 제목을 준다`() {
        val reference = reference(collectLevel = CollectLevel.AUTO, title = "노션 회의록 템플릿", memo = "메모")

        assertFalse(reference.memoOnly)
        assertEquals("노션 회의록 템플릿", reference.title)
    }

    @Test
    fun `시작 시점이 있는 유튜브 영상은 주소에 시작 시점을 붙인다`() {
        assertEquals(
            "https://youtu.be/abc?t=90",
            reference(
                platform = Platform.YOUTUBE,
                originalUrl = "https://youtu.be/abc",
                videoStartSeconds = 90,
            ).originalUrl,
        )
        assertEquals(
            "https://www.youtube.com/watch?v=abc&t=90",
            reference(
                platform = Platform.YOUTUBE,
                originalUrl = "https://www.youtube.com/watch?v=abc",
                videoStartSeconds = 90,
            ).originalUrl,
        )
    }

    @Test
    fun `start 로 시작 시점을 읽은 주소에 프래그먼트가 있으면 시작 시점을 프래그먼트 앞에 붙인다`() {
        val reference = reference(
            platform = Platform.YOUTUBE,
            originalUrl = "https://www.youtube.com/watch?v=abc&start=30#x",
            videoStartSeconds = 30,
        )

        assertEquals("https://www.youtube.com/watch?v=abc&start=30&t=30#x", reference.originalUrl)
    }

    @Test
    fun `프래그먼트에만 있는 t 는 시작 시점으로 보지 않는다`() {
        val reference = reference(
            platform = Platform.YOUTUBE,
            originalUrl = "https://www.youtube.com/watch?v=abc&start=30#?t=10",
            videoStartSeconds = 30,
        )

        assertEquals("https://www.youtube.com/watch?v=abc&start=30&t=30#?t=10", reference.originalUrl)
    }

    @Test
    fun `주소에 이미 시작 시점이 있으면 그대로 준다`() {
        val url = "https://youtu.be/abc?t=90"

        assertEquals(url, reference(platform = Platform.YOUTUBE, originalUrl = url, videoStartSeconds = 90).originalUrl)
    }

    @Test
    fun `시작 시점이 없으면 주소를 그대로 준다`() {
        assertEquals(
            "https://youtu.be/abc",
            reference(platform = Platform.YOUTUBE, originalUrl = "https://youtu.be/abc").originalUrl,
        )
    }

    private fun reference(
        platform: Platform = Platform.BLOG,
        collectLevel: CollectLevel = CollectLevel.AUTO,
        title: String? = "제목",
        memo: String? = null,
        originalUrl: String = "https://blog.example.com/1",
        videoStartSeconds: Int? = null,
        deletedAt: Instant? = null,
    ) = ChatAnswerReference.of(
        ItemSummary.of(
            savedItem(
                id = 1,
                createdAt = SAVED_AT,
                title = title,
                memo = memo,
                originalUrl = originalUrl,
                platform = platform,
                collectLevel = collectLevel,
                videoStartSeconds = videoStartSeconds,
                deletedAt = deletedAt,
            ),
        ),
        cited = true,
    )

    companion object {
        private val SAVED_AT = Instant.parse("2026-11-20T01:00:00Z")
    }
}
