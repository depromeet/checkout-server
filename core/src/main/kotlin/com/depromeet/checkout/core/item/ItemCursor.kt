package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.common.error.CommonError
import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.Base64

/**
 * S-2 목록에서 이어 받을 자리. 앞 페이지 마지막 카드의 (저장 시각, ID)이고, 그보다 뒤(오래된 것)부터 준다.
 * 키셋이라 스크롤하는 사이 저장 · 삭제 · 확인 · 북마크 해제가 있어도 같은 카드가 두 번 오거나 건너뛰지 않는다.
 */
data class ItemCursor(val savedAt: Instant, val id: Long) {
    /** 웹이 해석하지 않고 돌려보내는 문자열. */
    fun encode(): String = ENCODER.encodeToString("$savedAt$SEPARATOR$id".toByteArray())

    companion object {
        private const val SEPARATOR = '|'
        private val ENCODER = Base64.getUrlEncoder().withoutPadding()

        /** 서버가 만든 모양이 아니면 400 INVALID_INPUT. 상세에는 웹이 보낸 원문 대신 길이만 남긴다. */
        fun parse(value: String): ItemCursor {
            val decoded = try {
                String(Base64.getUrlDecoder().decode(value))
            } catch (e: IllegalArgumentException) {
                throw invalid(value)
            }
            val parts = decoded.split(SEPARATOR)
            if (parts.size != 2) throw invalid(value)
            val savedAt = try {
                Instant.parse(parts[0])
            } catch (e: DateTimeParseException) {
                throw invalid(value)
            }
            val id = parts[1].toLongOrNull() ?: throw invalid(value)
            return ItemCursor(savedAt, id)
        }

        /** 원인 예외는 붙이지 않는다. 디코딩 · 시각 해석 예외의 메시지에 원문이 들어 있다. */
        private fun invalid(value: String) =
            AppException(CommonError.INVALID_INPUT, "커서를 읽을 수 없다: length=${value.length}")
    }
}
