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
    fun `정리가 끝나지 않은 저장물까지 본 목록의 커서는 같은 조건으로만 읽힌다`() {
        val cursor = ItemCursor(SAVED_AT, 55, ItemListCondition(includeUnfinished = true))

        assertEquals(cursor, ItemCursor.parse(cursor.encode(), ItemListCondition(includeUnfinished = true)))
        assertInvalid { ItemCursor.parse(cursor.encode(), ItemListCondition(includeUnfinished = false)) }
        assertInvalid {
            ItemCursor.parse(ItemCursor(SAVED_AT, 55).encode(), ItemListCondition(includeUnfinished = true))
        }
    }

    @Test
    fun `조건이 있는 커서는 모든 조건이 같을 때만 읽힌다`() {
        val conditions = listOf(false, true).flatMap { includeUnfinished ->
            listOf(null, Category.PLACE, Category.DESIGN).flatMap { category ->
                (listOf(null) + ItemType.entries).flatMap { itemType ->
                    listOf(null, false, true).map { ItemListCondition(includeUnfinished, category, itemType, it) }
                }
            }
        }

        for (given in conditions) {
            val cursor = ItemCursor(SAVED_AT, 55, given)
            assertEquals(cursor, ItemCursor.parse(cursor.encode(), given))
            (conditions - given).forEach { other -> assertInvalid { ItemCursor.parse(cursor.encode(), other) } }
        }
    }

    @Test
    fun `새 조건 없이 정리가 끝나지 않은 저장물까지 본 커서는 지금까지 준 모양 그대로다`() {
        val before = base64("2026-12-12T03:00:00.123456Z|55|includeUnfinished")
        val condition = ItemListCondition(includeUnfinished = true)

        assertEquals(before, ItemCursor(SAVED_AT, 55, condition).encode())
        assertEquals(ItemCursor(SAVED_AT, 55, condition), ItemCursor.parse(before, condition))
    }

    @Test
    fun `조건 값이 모르는 값인 커서는 INVALID_INPUT 이다`() {
        listOf("category=UNKNOWN", "itemType=VIDEO", "confirmed=maybe", "category=PLACE|other=1").forEach {
            val encoded = base64("2026-12-12T03:00:00.123456Z|55|$it")

            assertInvalid { ItemCursor.parse(encoded) }
            assertInvalid { ItemCursor.parse(encoded, ItemListCondition(category = Category.PLACE)) }
        }
    }

    @Test
    fun `조건이 없는 커서는 지금까지 준 모양 그대로다`() {
        val before = base64("2026-12-12T03:00:00.123456Z|55")

        assertEquals(before, ItemCursor(SAVED_AT, 55).encode())
        assertEquals(ItemCursor(SAVED_AT, 55), ItemCursor.parse(before))
    }

    @Test
    fun `커서의 조건 자리가 서버가 만든 글자가 아니면 INVALID_INPUT 이다`() {
        listOf("", "true", "includeUnfinished|includeUnfinished").forEach { condition ->
            val encoded = base64("2026-12-12T03:00:00.123456Z|55|$condition")

            assertInvalid { ItemCursor.parse(encoded, ItemListCondition(includeUnfinished = false)) }
            assertInvalid { ItemCursor.parse(encoded, ItemListCondition(includeUnfinished = true)) }
        }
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
    fun `저장 시각이 받는 범위 밖인 커서는 INVALID_INPUT 이고 상세에 길이만 남긴다`() {
        val outOfRange = listOf(
            "+300000-01-01T00:00:00Z",
            "-5000-01-01T00:00:00Z",
            "+1000000000-12-31T23:59:59Z",
            "-1000000000-01-01T00:00:00Z",
            "1969-12-31T23:59:59.999999999Z",
            "9999-12-31T23:59:59.000000001Z",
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
    fun `저장 시각이 받는 범위의 양 끝인 커서는 읽힌다`() {
        val edges = listOf(
            ItemCursor(Instant.parse("1970-01-01T00:00:00Z"), 55),
            ItemCursor(Instant.parse("9999-12-31T23:59:59Z"), 55),
        )

        edges.forEach { assertEquals(it, ItemCursor.parse(it.encode())) }
    }

    private fun assertInvalid(block: () -> Unit) {
        assertEquals(CommonError.INVALID_INPUT, assertFailsWith<AppException> { block() }.errorCode)
    }

    private fun base64(value: String): String =
        java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(value.toByteArray())

    companion object {
        private val SAVED_AT = Instant.parse("2026-12-12T03:00:00.123456Z")
    }
}
