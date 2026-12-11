package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.common.error.CommonError
import org.junit.jupiter.api.Test
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull

class ItemCursorTest {
    @Test
    fun `만든 커서 문자열을 읽으면 같은 저장 시각과 ID 가 나온다`() {
        val cursor = ItemCursor(Instant.parse("2026-12-12T03:00:00.123456Z"), 55)

        assertEquals(cursor, ItemCursor.parse(cursor.encode()))
    }

    @Test
    fun `base64 가 아닌 커서는 INVALID_INPUT 이다`() {
        val error = assertFailsWith<AppException> { ItemCursor.parse("!!!") }

        assertEquals(CommonError.INVALID_INPUT, error.errorCode)
    }

    @Test
    fun `모양이 다른 커서는 INVALID_INPUT 이다`() {
        val encoded = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString("abc".toByteArray())

        val error = assertFailsWith<AppException> { ItemCursor.parse(encoded) }

        assertEquals(CommonError.INVALID_INPUT, error.errorCode)
    }

    @Test
    fun `잘못된 커서는 원문 대신 길이만 상세에 남기고 원인 예외를 붙이지 않는다`() {
        val raw = "raw-cursor-marker!!"

        val error = assertFailsWith<AppException> { ItemCursor.parse(raw) }

        assertEquals("커서를 읽을 수 없다: length=${raw.length}", error.detail)
        assertFalse(raw in error.message.orEmpty())
        assertNull(error.cause)
    }

    @Test
    fun `저장 시각이 DB 가 받는 범위 밖인 커서는 INVALID_INPUT 이고 상세에 길이만 남긴다`() {
        val outOfRange = listOf(
            "+300000-01-01T00:00:00Z",
            "-5000-01-01T00:00:00Z",
            "+1000000000-12-31T23:59:59Z",
            "-1000000000-01-01T00:00:00Z",
            "+294276-12-31T23:59:59.999999001Z",
            "-4713-12-31T23:59:59.999999999Z",
        )

        outOfRange.forEach { savedAt ->
            val encoded = ItemCursor(Instant.parse(savedAt), 55).encode()

            val error = assertFailsWith<AppException>(savedAt) { ItemCursor.parse(encoded) }

            assertEquals(CommonError.INVALID_INPUT, error.errorCode, savedAt)
            assertEquals("커서를 읽을 수 없다: length=${encoded.length}", error.detail, savedAt)
            assertNull(error.cause, savedAt)
        }
    }

    @Test
    fun `저장 시각이 DB 가 받는 범위의 양 끝인 커서는 읽힌다`() {
        val edges = listOf(
            ItemCursor(Instant.parse("-4712-01-01T00:00:00Z"), 55),
            ItemCursor(Instant.parse("+294276-12-31T23:59:59.999999Z"), 55),
        )

        edges.forEach { assertEquals(it, ItemCursor.parse(it.encode())) }
    }
}
