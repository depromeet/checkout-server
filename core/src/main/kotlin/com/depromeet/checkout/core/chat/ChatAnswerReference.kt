package com.depromeet.checkout.core.chat

import com.depromeet.checkout.core.item.CollectLevel
import com.depromeet.checkout.core.item.OriginalUrl
import com.depromeet.checkout.core.item.Platform
import java.time.Instant

/**
 * 답변의 관련 저장물 한 건(조회 모델). 제목과 저장일은 지금 저장물의 값이다.
 * 지운 저장물은 [title] · [originalUrl] 이 null 이고 [memoOnly] 는 거짓이다.
 */
data class ChatAnswerReference(
    val savedItemId: Long,
    val title: String?,
    val savedAt: Instant,
    val originalUrl: String?,
    /** 참이면 답변에 쓴 저장물, 거짓이면 관련 자료. */
    val cited: Boolean,
    /** 내용 없이 메모만 있는 저장물. */
    val memoOnly: Boolean,
    val deleted: Boolean,
) {
    companion object {
        /**
         * 저장물의 지금 값으로 만든다. 메모만 있는 저장물의 제목은 메모다(PRD CHAT-02, be/api-chat.md 5절 1번).
         * 링크만 저장된 저장물도 답변 뒤에 메모를 지웠으면 메모만 있는 저장물이 아니다. 제목은 지금 제목이고, 없으면 null 이다.
         * 유튜브 시작 시점은 저장물 상세와 같이 [OriginalUrl.withStart] 로 붙인다.
         */
        fun of(
            savedItemId: Long,
            cited: Boolean,
            savedAt: Instant,
            title: String?,
            memo: String?,
            originalUrl: String,
            platform: Platform,
            collectLevel: CollectLevel,
            videoStartSeconds: Int?,
            deletedAt: Instant?,
        ): ChatAnswerReference {
            if (deletedAt != null) {
                return ChatAnswerReference(savedItemId, null, savedAt, null, cited, memoOnly = false, deleted = true)
            }
            val memoOnly = collectLevel == CollectLevel.LINK_MEMO && memo != null
            return ChatAnswerReference(
                savedItemId = savedItemId,
                title = if (memoOnly) memo else title,
                savedAt = savedAt,
                originalUrl = OriginalUrl.withStart(originalUrl, platform, videoStartSeconds),
                cited = cited,
                memoOnly = memoOnly,
                deleted = false,
            )
        }
    }
}
