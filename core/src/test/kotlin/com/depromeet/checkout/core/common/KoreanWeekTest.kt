package com.depromeet.checkout.core.common

import org.junit.jupiter.api.Test
import java.time.Instant
import kotlin.test.assertEquals

class KoreanWeekTest {
    @Test
    fun `한 주는 한국 시간 월요일 0시에 시작한다`() {
        val sundayNight = Instant.parse("2026-12-27T14:59:59Z")
        val mondayMidnight = Instant.parse("2026-12-27T15:00:00Z")

        assertEquals(Instant.parse("2026-12-20T15:00:00Z"), KoreanWeek.start(sundayNight))
        assertEquals(mondayMidnight, KoreanWeek.nextStart(sundayNight))
        assertEquals(mondayMidnight, KoreanWeek.start(mondayMidnight))
        assertEquals(Instant.parse("2027-01-03T15:00:00Z"), KoreanWeek.nextStart(mondayMidnight))
    }
}
