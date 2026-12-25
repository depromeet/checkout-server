package com.depromeet.checkout.core.chat

import java.time.Instant

/**
 * 메모리에 저장하는 [ChatRepository]. 번호 발급과 유일 제약(회원마다 살아 있는 대화 하나)을 실제 구현처럼 지킨다.
 * 잠금은 흉내 내지 않는다.
 */
class FakeChatRepository : ChatRepository {
    private val chats = mutableMapOf<Long, Chat>()
    private var sequence = 0L

    override fun save(chat: Chat): Chat {
        if (chat.deletedAt == null) {
            check(chats.values.none { it.memberId == chat.memberId && it.deletedAt == null && it.id != chat.id }) {
                "살아 있는 대화 중복"
            }
        }
        val saved = chat.copy(id = chat.id ?: ++sequence)
        chats[saved.id!!] = saved
        return saved
    }

    override fun findById(id: Long): Chat? = chats[id]

    override fun findActive(memberId: Long): Chat? = chats.values.firstOrNull {
        it.memberId == memberId &&
            it.deletedAt == null
    }

    override fun lockActive(memberId: Long): Chat? = findActive(memberId)

    override fun lockOrCreateActive(memberId: Long, now: Instant): Chat =
        findActive(memberId) ?: save(Chat.create(memberId, now))

    override fun delete(chatId: Long, now: Instant) {
        val chat = chats[chatId] ?: return
        if (chat.deletedAt == null) chats[chatId] = chat.copy(deletedAt = now)
    }

    override fun findIdsIncludingDeleted(memberId: Long): List<Long> =
        chats.values.filter { it.memberId == memberId }.map { it.id!! }

    override fun purge(memberId: Long): Int {
        val ids = findIdsIncludingDeleted(memberId)
        ids.forEach(chats::remove)
        return ids.size
    }
}
