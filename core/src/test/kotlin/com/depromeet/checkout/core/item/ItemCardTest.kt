package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.link.FakeRegistrableDomains
import com.depromeet.checkout.core.link.Platform
import org.junit.jupiter.api.Test
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ItemCardTest {
    @Test
    fun `저장소가 준 카드에는 플랫폼 이름이 없고 원문 주소의 도메인으로 채운다`() {
        val card = card("https://www.instagram.com/p/abc")

        val named = card.withPlatformName(FakeRegistrableDomains())

        assertNull(card.platformName)
        assertEquals("인스타그램", named.platformName)
        assertEquals(
            "example",
            card("https://blog.example.com/a").withPlatformName(FakeRegistrableDomains()).platformName,
        )
    }

    private fun card(originalUrl: String) = ItemCard(
        itemId = 1,
        title = null,
        thumbnailUrl = null,
        platform = Platform.OTHER,
        savedAt = Instant.parse("2026-12-01T00:00:00Z"),
        memo = null,
        confirmed = false,
        bookmarked = false,
        originalUrl = originalUrl,
        platformName = null,
        category = null,
        processStatus = ProcessStatus.DONE,
    )
}
