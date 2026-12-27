package com.depromeet.checkout.core.chat

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.item.itemService
import com.depromeet.checkout.core.member.FakeMemberRepository
import com.depromeet.checkout.core.member.MemberAccountService
import com.depromeet.checkout.core.member.MemberConsentService
import org.junit.jupiter.api.Test
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** 탈퇴한 회원의 보관 기간이 끝나 대화를 없앤다. 테이블마다 남은 행이 없는지는 infra 의 `WithdrawnMemberCleanupStorageTest` 가 본다. */
class ChatRetentionExpiredTest {
    private val clock = FixedClock(NOW)
    private val chats = FakeChatRepository()
    private val messages = FakeChatMessageRepository(chats, clock)
    private val accounts = MemberAccountService(FakeMemberRepository())
    private val items = itemService(clock = clock)
    private val service = ChatService(
        chats,
        messages,
        items,
        MemberConsentService(FakeMemberRepository()),
        accounts,
        ChatWriteService(chats, messages, items, accounts),
        FakeChatAnswerRunner(),
        clock,
    )

    @Test
    fun `회원의 대화를 지운 것까지 메시지 · 관련 저장물과 함께 없앤다`() {
        val old = saveChat(MEMBER_ID)
        chats.delete(old.chatId, NOW)
        val current = saveChat(MEMBER_ID)

        service.onMemberRetentionExpired(MEMBER_ID)

        listOf(old, current).forEach {
            assertNull(chats.findById(it.chatId))
            assertEquals(emptyList(), messages.findByChatId(it.chatId))
            assertEquals(emptyList(), messages.findReferences(it.answerId))
        }
    }

    @Test
    fun `다른 회원의 대화는 그대로 둔다`() {
        saveChat(MEMBER_ID)
        val other = saveChat(OTHER_ID)

        service.onMemberRetentionExpired(MEMBER_ID)

        assertNotNull(chats.findById(other.chatId))
        assertEquals(2, messages.findByChatId(other.chatId).size)
        assertEquals(1, messages.findReferences(other.answerId).size)
    }

    private fun saveChat(memberId: Long): SavedChat {
        val chatId = chats.save(Chat.create(memberId, NOW)).id!!
        messages.save(ChatMessage.question(chatId, "질문", NOW))
        val answer = messages.save(ChatMessage.answer(chatId, NOW))
        messages.complete(answer.id!!, answer.attempt, "답변", listOf(ChatMessageReference(answer.id, 10, 0, true)), NOW)
        return SavedChat(chatId, answer.id)
    }

    private data class SavedChat(val chatId: Long, val answerId: Long)

    companion object {
        private const val MEMBER_ID = 1L
        private const val OTHER_ID = 2L
        private val NOW = Instant.parse("2026-12-12T03:00:00Z")
    }
}
