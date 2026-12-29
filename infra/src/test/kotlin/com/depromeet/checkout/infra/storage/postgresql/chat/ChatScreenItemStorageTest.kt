package com.depromeet.checkout.infra.storage.postgresql.chat

import com.depromeet.checkout.core.chat.Chat
import com.depromeet.checkout.core.chat.ChatAnswerReference
import com.depromeet.checkout.core.chat.ChatMessage
import com.depromeet.checkout.core.chat.ChatMessageReference
import com.depromeet.checkout.core.chat.ChatMessageRepository
import com.depromeet.checkout.core.chat.ChatMessageRole
import com.depromeet.checkout.core.chat.ChatMessageStatus
import com.depromeet.checkout.core.chat.ChatRepository
import com.depromeet.checkout.core.chat.ChatSavedItemState
import com.depromeet.checkout.core.chat.ChatService
import com.depromeet.checkout.core.chat.ChatWriteService
import com.depromeet.checkout.core.chat.FakeChatAnswerRunner
import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.item.ItemType
import com.depromeet.checkout.core.item.SavedItem
import com.depromeet.checkout.core.item.SavedItemRepository
import com.depromeet.checkout.core.item.itemService
import com.depromeet.checkout.core.link.CollectLevel
import com.depromeet.checkout.core.link.Platform
import com.depromeet.checkout.core.member.FakeMemberRepository
import com.depromeet.checkout.core.member.MemberAccountService
import com.depromeet.checkout.core.member.MemberConsentService
import com.depromeet.checkout.core.member.agreedMember
import com.depromeet.checkout.infra.storage.postgresql.StorageTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.sql.Timestamp
import kotlin.test.assertEquals

/** 채팅 화면(C-1)에 나오는 저장물 값을 실제 DB 로 확인한다. 저장물 유무 · 정리 중 여부, 답변의 관련 저장물. */
class ChatScreenItemStorageTest : StorageTest() {
    @Autowired
    private lateinit var chatRepository: ChatRepository

    @Autowired
    private lateinit var messageRepository: ChatMessageRepository

    @Autowired
    private lateinit var savedItemRepository: SavedItemRepository

    @Test
    fun `저장물이 없으면 저장물 상태가 모두 거짓이다`() {
        assertEquals(ChatSavedItemState(hasSavedItems = false, hasProcessingItems = false), savedItemState())
    }

    @Test
    fun `정리 전이나 정리 중인 저장물이 있으면 정리 중 저장물이 있다`() {
        val id = insertItem(hash = "a")

        listOf("PENDING", "PROCESSING").forEach { status ->
            jdbcTemplate.update("update saved_item set process_status = ? where id = ?", status, id)

            assertEquals(ChatSavedItemState(hasSavedItems = true, hasProcessingItems = true), savedItemState())
        }
    }

    @Test
    fun `정리가 끝난 저장물만 있으면 정리 중 저장물이 없다`() {
        val id = insertItem(hash = "a")
        jdbcTemplate.update("update saved_item set process_status = 'DONE' where id = ?", id)
        val failedId = insertItem(hash = "b")
        jdbcTemplate.update("update saved_item set process_status = 'FAILED' where id = ?", failedId)

        assertEquals(ChatSavedItemState(hasSavedItems = true, hasProcessingItems = false), savedItemState())
    }

    @Test
    fun `지운 저장물과 다른 회원의 저장물은 세지 않는다`() {
        delete(insertItem(hash = "a"))
        insertItem(hash = "b", memberId = 2)

        assertEquals(ChatSavedItemState(hasSavedItems = false, hasProcessingItems = false), savedItemState())
    }

    @Test
    fun `관련 저장물은 지금 저장물 값으로 순서대로 준다`() {
        val video = insertItem("a", "https://youtu.be/abc", Platform.YOUTUBE)
        jdbcTemplate.update("update saved_item set title = '바뀐 제목', video_start_seconds = 90 where id = ?", video)
        val memo = insertItem("b", "https://instagram.com/p/1", collectLevel = CollectLevel.LINK_MEMO, memo = "릴스")
        val deleted = insertItem("c").also { delete(it) }
        val answerId = saveAnswer()
        messageRepository.saveReferences(
            listOf(
                ChatMessageReference(answerId, video, 0, cited = true),
                ChatMessageReference(answerId, deleted, 2, cited = false),
                ChatMessageReference(answerId, memo, 1, cited = false),
            ),
        )

        val expected = listOf(
            ChatAnswerReference(
                video,
                ItemType.LINK,
                "바뀐 제목",
                NOW,
                "https://youtu.be/abc?t=90",
                cited = true,
                memoOnly = false,
                deleted = false,
            ),
            ChatAnswerReference(
                memo,
                ItemType.LINK,
                "릴스",
                NOW,
                "https://instagram.com/p/1",
                cited = false,
                memoOnly = true,
                deleted = false,
            ),
            ChatAnswerReference(
                deleted,
                ItemType.LINK,
                null,
                NOW,
                null,
                cited = false,
                memoOnly = false,
                deleted = true,
            ),
        )
        assertEquals(mapOf(answerId to expected), references())
    }

    @Test
    fun `답변마다 자기 관련 저장물만 붙이고 관련 저장물이 없는 답변은 비운다`() {
        val shared = insertItem("a")
        val onlySecond = insertItem("b")
        val first = saveAnswer()
        val second = saveAnswer()
        val none = saveAnswer()
        messageRepository.saveReferences(
            listOf(
                ChatMessageReference(first, shared, 0, cited = true),
                ChatMessageReference(second, onlySecond, 0, cited = true),
                ChatMessageReference(second, shared, 1, cited = false),
            ),
        )

        val ids = references().mapValues { (_, references) -> references.map { it.savedItemId to it.cited } }

        assertEquals(
            mapOf(
                first to listOf(shared to true),
                second to listOf(onlySecond to true, shared to false),
                none to emptyList(),
            ),
            ids,
        )
    }

    @Test
    fun `저장물 행이 없는 관련 저장물은 뺀다`() {
        val item = insertItem("a")
        val answerId = saveAnswer()
        messageRepository.saveReferences(
            listOf(
                ChatMessageReference(answerId, item + 1_000, 0, cited = true),
                ChatMessageReference(answerId, item, 1, cited = true),
            ),
        )

        assertEquals(listOf(item), references().getValue(answerId).map { it.savedItemId })
    }

    private fun savedItemState() = service().current(MEMBER_ID, null, 10).savedItems

    private fun references() = service().current(MEMBER_ID, null, 10).messages.associate {
        it.message.id!! to it.references
    }

    private fun service(): ChatService {
        val members = FakeMemberRepository().apply { save(agreedMember(id = MEMBER_ID)) }
        val accounts = MemberAccountService(members)
        val items = itemService(savedItemRepository)
        return ChatService(
            chatRepository,
            messageRepository,
            items,
            MemberConsentService(members),
            accounts,
            ChatWriteService(chatRepository, messageRepository, items, accounts),
            FakeChatAnswerRunner(),
            FixedClock(NOW),
        )
    }

    private fun saveAnswer(): Long {
        val chat = chatRepository.findActive(MEMBER_ID) ?: chatRepository.save(Chat.create(MEMBER_ID, NOW))
        return messageRepository.save(
            ChatMessage(null, chat.id!!, ChatMessageRole.ASSISTANT, "답변", ChatMessageStatus.DONE, null, 0, NOW, NOW),
        ).id!!
    }

    private fun delete(id: Long) {
        jdbcTemplate.update("update saved_item set deleted_at = ? where id = ?", Timestamp.from(NOW), id)
    }

    private fun insertItem(
        hash: String,
        url: String = "https://example.com/$hash",
        platform: Platform = Platform.OTHER,
        collectLevel: CollectLevel = CollectLevel.AUTO,
        memo: String? = null,
        memberId: Long = MEMBER_ID,
    ): Long = savedItemRepository.insert(
        SavedItem.create(
            memberId = memberId,
            originalUrl = url,
            normalizedUrl = url,
            normalizedUrlHash = hash.repeat(64),
            platform = platform,
            collectLevel = collectLevel,
            memo = memo,
            now = NOW,
        ),
    ).id

    companion object {
        private const val MEMBER_ID = 1L
    }
}
