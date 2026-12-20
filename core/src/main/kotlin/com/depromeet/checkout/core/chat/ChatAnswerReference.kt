package com.depromeet.checkout.core.chat

import com.depromeet.checkout.core.item.CollectLevel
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
        private val START_PARAM = Regex("[?&]t=")

        /**
         * 저장물의 지금 값으로 만든다. 메모만 있는 저장물의 제목은 메모다(PRD CHAT-02, be/api-chat.md 5절 1번).
         * 유튜브 시작 시점은 주소에 없을 때만 `t` 로 붙인다.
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
            val memoOnly = collectLevel == CollectLevel.LINK_MEMO
            return ChatAnswerReference(
                savedItemId = savedItemId,
                title = if (memoOnly) memo ?: title else title,
                savedAt = savedAt,
                originalUrl = withStart(originalUrl, platform, videoStartSeconds),
                cited = cited,
                memoOnly = memoOnly,
                deleted = false,
            )
        }

        private fun withStart(url: String, platform: Platform, startSeconds: Int?): String {
            if (platform != Platform.YOUTUBE || startSeconds == null || START_PARAM.containsMatchIn(url)) return url
            val separator = if (url.contains('?')) '&' else '?'
            return "$url${separator}t=$startSeconds"
        }
    }
}
