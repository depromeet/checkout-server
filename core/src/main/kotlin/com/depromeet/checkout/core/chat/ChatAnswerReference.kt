package com.depromeet.checkout.core.chat

import com.depromeet.checkout.core.item.ItemSummary
import com.depromeet.checkout.core.item.ItemType
import java.time.Instant

/**
 * 답변의 관련 저장물 한 건(조회 모델). 제목과 저장일은 지금 저장물의 값이다.
 * 지운 저장물은 [title] · [originalUrl] 이 null 이고 [memoOnly] 는 거짓이다.
 */
data class ChatAnswerReference(
    val savedItemId: Long,
    val itemType: ItemType,
    val title: String?,
    val savedAt: Instant,
    val originalUrl: String?,
    /** 참이면 답변에 쓴 저장물, 거짓이면 찾았지만 답변에 쓰지 않은 저장물. */
    val cited: Boolean,
    /** 내용 없이 메모만 있는 저장물. */
    val memoOnly: Boolean,
    val deleted: Boolean,
) {
    companion object {
        /** 저장물의 지금 값으로 만든다. 메모만 있는 저장물의 제목은 메모다(PRD CHAT-02, be/api-chat.md 5절 1번). */
        fun of(item: ItemSummary, cited: Boolean) = ChatAnswerReference(
            savedItemId = item.savedItemId,
            itemType = item.itemType,
            title = if (item.memoOnly) item.memo else item.title,
            savedAt = item.savedAt,
            originalUrl = item.originalUrl,
            cited = cited,
            memoOnly = item.memoOnly,
            deleted = item.deleted,
        )
    }
}
