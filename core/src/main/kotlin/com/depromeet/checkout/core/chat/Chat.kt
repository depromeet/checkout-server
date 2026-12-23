package com.depromeet.checkout.core.chat

import java.time.Instant

/** 꺼내 쓰기 대화. 지운 대화는 남기고, 지우지 않은(살아 있는) 대화는 회원당 하나다(DB 유일 인덱스). */
data class Chat(
    val id: Long?,
    val memberId: Long,
    /** 지금은 채우는 곳이 없어 늘 null 이다. 화면에는 노출하지 않는다. */
    val title: String?,
    val createdAt: Instant,
    val deletedAt: Instant?,
) {
    init {
        require(title == null || title.length <= TITLE_MAX) { "제목은 ${TITLE_MAX}자 이하다" }
    }

    companion object {
        const val TITLE_MAX = 100

        fun create(memberId: Long, now: Instant): Chat = Chat(
            id = null,
            memberId = memberId,
            title = null,
            createdAt = now,
            deletedAt = null,
        )
    }
}
