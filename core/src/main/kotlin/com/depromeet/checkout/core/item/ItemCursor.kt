package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.common.error.CommonError
import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.Base64

/**
 * S-2 목록에서 이어 받을 자리. 앞 페이지 마지막 카드의 (저장 시각, ID)이고, 그보다 뒤(오래된 것)부터 준다.
 * 키셋이라 스크롤하는 사이 저장 · 삭제 · 확인 · 북마크 해제가 있어도 같은 카드가 두 번 오거나 건너뛰지 않는다.
 *
 * [includeUnfinished] 는 정리가 끝나지 않은 저장물까지 본 목록인지다. 다른 조건의 목록은 이어 받을 수 없다([parse]).
 */
data class ItemCursor(val savedAt: Instant, val id: Long, val includeUnfinished: Boolean = false) {
    /** 웹이 해석하지 않고 돌려보내는 문자열. 조건은 참일 때만 붙여, 거짓이면 조건이 생기기 전에 준 커서와 모양이 같다. */
    fun encode(): String {
        val condition = if (includeUnfinished) "$SEPARATOR$INCLUDE_UNFINISHED" else ""
        return ENCODER.encodeToString("$savedAt$SEPARATOR$id$condition".toByteArray())
    }

    companion object {
        private const val SEPARATOR = '|'
        private const val INCLUDE_UNFINISHED = "includeUnfinished"
        private val ENCODER = Base64.getUrlEncoder().withoutPadding()

        /*
         * 커서는 서명이 없어 누구나 만들 수 있고, Instant.parse 는 ±10억 년까지 읽는다. 저장 시각이 이 범위 밖이면 400 으로 거절한다.
         * 서버가 만든 커서는 실제 저장 시각이라 이 안에 있고, 이 범위의 양 끝은 PostgreSQL 에서 받는 것을 저장소 테스트로 확인한다(JpaSavedItemCollectionTest · JpaSavedItemImportTest).
         */
        private val MIN_SAVED_AT: Instant = Instant.parse("1970-01-01T00:00:00Z")
        private val MAX_SAVED_AT: Instant = Instant.parse("9999-12-31T23:59:59Z")

        /**
         * 서버가 만든 모양이 아니거나, 저장 시각이 받는 범위 밖이거나, 지금 요청의 [includeUnfinished] 와 다른 조건으로 받은 커서면
         * 400 INVALID_INPUT. 조건이 없는 커서는 거짓으로 받은 것이다. 상세에는 웹이 보낸 원문 대신 길이만 남긴다.
         */
        fun parse(value: String, includeUnfinished: Boolean = false): ItemCursor {
            val decoded = try {
                String(Base64.getUrlDecoder().decode(value))
            } catch (e: IllegalArgumentException) {
                throw invalid(value)
            }
            val parts = decoded.split(SEPARATOR)
            val condition = if (includeUnfinished) listOf(INCLUDE_UNFINISHED) else emptyList()
            if (parts.size < 2 || parts.drop(2) != condition) throw invalid(value)
            val savedAt = try {
                Instant.parse(parts[0])
            } catch (e: DateTimeParseException) {
                throw invalid(value)
            }
            if (savedAt !in MIN_SAVED_AT..MAX_SAVED_AT) throw invalid(value)
            val id = parts[1].toLongOrNull() ?: throw invalid(value)
            return ItemCursor(savedAt, id, includeUnfinished)
        }

        /** 원인 예외는 붙이지 않는다. 디코딩 · 시각 해석 예외의 메시지에 원문이 들어 있다. */
        private fun invalid(value: String) =
            AppException(CommonError.INVALID_INPUT, "커서를 읽을 수 없다: length=${value.length}")
    }
}
