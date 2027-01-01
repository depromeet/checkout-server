package com.depromeet.checkout.core.metric

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class EntryPathTest {
    @Test
    fun `정해진 값은 그 경로로 바꾼다`() {
        assertEquals(EntryPath.CHAT, EntryPath.from("CHAT"))
    }

    @Test
    fun `모르는 값은 null 이다`() {
        assertNull(EntryPath.from("HOME"))
    }

    @Test
    fun `영문 대문자와 밑줄로 된 30자 이하인 값만 로그에 적는다`() {
        assertEquals("NEW_SCREEN", EntryPath.loggable("NEW_SCREEN"))
        assertEquals("A".repeat(30), EntryPath.loggable("A".repeat(30)))
        listOf("", "A".repeat(31), "home", "HOME1", "메모", "HOME\nWARN", "HOME\n").forEach {
            assertNull(EntryPath.loggable(it), it)
        }
    }
}
