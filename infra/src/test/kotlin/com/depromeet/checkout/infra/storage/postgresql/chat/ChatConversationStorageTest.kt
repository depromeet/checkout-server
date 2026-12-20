package com.depromeet.checkout.infra.storage.postgresql.chat

import com.depromeet.checkout.core.chat.Chat
import com.depromeet.checkout.core.chat.ChatAnswerReference
import com.depromeet.checkout.core.chat.ChatMessage
import com.depromeet.checkout.core.chat.ChatMessageFailCode
import com.depromeet.checkout.core.chat.ChatMessageReference
import com.depromeet.checkout.core.chat.ChatMessageRepository
import com.depromeet.checkout.core.chat.ChatMessageRole
import com.depromeet.checkout.core.chat.ChatMessageStatus
import com.depromeet.checkout.core.chat.ChatRepository
import com.depromeet.checkout.core.chat.ChatSavedItemState
import com.depromeet.checkout.core.item.CollectLevel
import com.depromeet.checkout.core.item.Platform
import com.depromeet.checkout.core.item.SavedItem
import com.depromeet.checkout.core.item.SavedItemRepository
import com.depromeet.checkout.infra.storage.postgresql.StorageTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.support.TransactionTemplate
import java.time.Instant
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 채팅 API 가 쓰는 대화 잠금 · 페이지 · 한도 · 조건부 갱신 · 관련 저장물 조회. */
class ChatConversationStorageTest : StorageTest() {
    @Autowired
    private lateinit var chatRepository: ChatRepository

    @Autowired
    private lateinit var messageRepository: ChatMessageRepository

    @Autowired
    private lateinit var savedItemRepository: SavedItemRepository

    @Autowired
    private lateinit var transactionTemplate: TransactionTemplate

    @Test
    fun `살아 있는 대화가 없으면 만들어 잠근다`() {
        val chat = transactionTemplate.execute { chatRepository.lockOrCreateActive(1, NOW) }!!

        assertEquals(chat, chatRepository.findActive(1))
    }

    @Test
    fun `살아 있는 대화가 있으면 그 대화를 잠근다`() {
        val existing = chatRepository.save(Chat.create(1, NOW))

        val locked = transactionTemplate.execute { chatRepository.lockOrCreateActive(1, NOW) }

        assertEquals(existing, locked)
    }

    @Test
    fun `동시에 대화를 만들어도 하나만 생긴다`() {
        val ready = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)

        val chats = try {
            val futures = (1..2).map {
                executor.submit(
                    Callable {
                        ready.await()
                        transactionTemplate.execute { chatRepository.lockOrCreateActive(1, NOW) }!!
                    },
                )
            }
            ready.countDown()
            futures.map { it.get(10, TimeUnit.SECONDS) }
        } finally {
            executor.shutdownNow()
        }

        assertEquals(1, chats.map { it.id }.toSet().size)
        assertEquals(1, jdbcTemplate.queryForObject("select count(*) from chat where member_id = 1", Int::class.java))
    }

    @Test
    fun `지운 대화는 살아 있는 대화로 읽히지 않는다`() {
        val chat = chatRepository.save(Chat.create(1, NOW))

        chatRepository.delete(chat.id!!, NOW)

        assertNull(chatRepository.findActive(1))
        assertNull(transactionTemplate.execute { chatRepository.lockActive(1) })
        assertEquals(NOW, chatRepository.findById(chat.id!!)!!.deletedAt)
    }

    @Test
    fun `저장물이 없으면 저장물 상태가 모두 거짓이다`() {
        assertEquals(
            ChatSavedItemState(hasSavedItems = false, hasProcessingItems = false),
            chatRepository.findSavedItemState(1),
        )
    }

    @Test
    fun `정리 전인 저장물이 있으면 정리 중 저장물이 있다`() {
        insertItem(memberId = 1, hash = "a")

        assertEquals(
            ChatSavedItemState(hasSavedItems = true, hasProcessingItems = true),
            chatRepository.findSavedItemState(1),
        )
    }

    @Test
    fun `정리가 끝난 저장물만 있으면 정리 중 저장물이 없다`() {
        val id = insertItem(memberId = 1, hash = "a")
        jdbcTemplate.update("update saved_item set process_status = 'DONE' where id = ?", id)
        val failedId = insertItem(memberId = 1, hash = "b")
        jdbcTemplate.update("update saved_item set process_status = 'FAILED' where id = ?", failedId)

        assertEquals(
            ChatSavedItemState(hasSavedItems = true, hasProcessingItems = false),
            chatRepository.findSavedItemState(1),
        )
    }

    @Test
    fun `지운 저장물과 다른 회원의 저장물은 세지 않는다`() {
        val id = insertItem(memberId = 1, hash = "a")
        jdbcTemplate.update("update saved_item set deleted_at = ? where id = ?", java.sql.Timestamp.from(NOW), id)
        insertItem(memberId = 2, hash = "b")

        assertEquals(
            ChatSavedItemState(hasSavedItems = false, hasProcessingItems = false),
            chatRepository.findSavedItemState(1),
        )
    }

    @Test
    fun `메시지를 before 앞에서 최신 size 건만 오래된 것부터 읽는다`() {
        val chatId = chatRepository.save(Chat.create(1, NOW)).id!!
        val ids = (1..5).map { messageRepository.save(done(chatId, ChatMessageRole.USER, "질문 $it")).id!! }

        assertEquals(ids.subList(3, 5), messageRepository.findPage(chatId, null, 2).map { it.id })
        assertEquals(ids.subList(1, 3), messageRepository.findPage(chatId, ids[3], 2).map { it.id })
        assertEquals(ids.last(), messageRepository.findLast(chatId)!!.id)
    }

    @Test
    fun `만드는 중인 답변이 있는지 본다`() {
        val chatId = chatRepository.save(Chat.create(1, NOW)).id!!
        assertFalse(messageRepository.existsGenerating(chatId))

        messageRepository.save(ChatMessage.answer(chatId, NOW))

        assertTrue(messageRepository.existsGenerating(chatId))
    }

    @Test
    fun `하루 질문 수는 회원의 DONE 과 GENERATING 답변만 세고 지운 대화도 센다`() {
        val deleted = chatRepository.save(Chat.create(1, NOW)).id!!
        messageRepository.save(done(deleted, ChatMessageRole.ASSISTANT, "답변"))
        chatRepository.delete(deleted, NOW)
        val chatId = chatRepository.save(Chat.create(1, NOW)).id!!
        messageRepository.save(done(chatId, ChatMessageRole.USER, "질문"))
        messageRepository.save(failed(chatId, ChatMessageFailCode.ERROR))
        messageRepository.save(failed(chatId, ChatMessageFailCode.LIMIT_EXCEEDED))
        messageRepository.save(ChatMessage.answer(chatId, NOW))
        messageRepository.save(
            done(chatId, ChatMessageRole.ASSISTANT, "어제 답변").copy(createdAt = NOW.minusSeconds(86_400)),
        )
        val other = chatRepository.save(Chat.create(2, NOW)).id!!
        messageRepository.save(done(other, ChatMessageRole.ASSISTANT, "다른 회원 답변"))

        assertEquals(2, messageRepository.countAnswersSince(setOf(1), NOW.minusSeconds(60)))
    }

    @Test
    fun `하루 질문 수는 여러 회원의 답변을 함께 세고 목록에 없는 회원은 세지 않는다`() {
        val first = chatRepository.save(Chat.create(1, NOW)).id!!
        messageRepository.save(done(first, ChatMessageRole.ASSISTANT, "답변"))
        val third = chatRepository.save(Chat.create(3, NOW)).id!!
        messageRepository.save(done(third, ChatMessageRole.ASSISTANT, "다시 가입한 뒤 답변"))
        val other = chatRepository.save(Chat.create(2, NOW)).id!!
        messageRepository.save(done(other, ChatMessageRole.ASSISTANT, "다른 회원 답변"))

        assertEquals(2, messageRepository.countAnswersSince(setOf(1, 3), NOW.minusSeconds(60)))
    }

    @Test
    fun `시도 번호가 맞는 만드는 중 답변을 완료하고 관련 저장물을 함께 저장한다`() {
        val chatId = chatRepository.save(Chat.create(1, NOW)).id!!
        val answer = messageRepository.save(ChatMessage.answer(chatId, NOW))
        val references = listOf(ChatMessageReference(answer.id!!, 10, 0, cited = true))

        val completed = messageRepository.complete(answer.id!!, 0, "답변 글", references, LATER)

        assertTrue(completed)
        val stored = messageRepository.findById(answer.id!!)!!
        assertEquals(ChatMessageStatus.DONE, stored.status)
        assertEquals("답변 글", stored.content)
        assertEquals(LATER, stored.updatedAt)
        assertEquals(references, messageRepository.findReferences(answer.id!!))
    }

    @Test
    fun `시도 번호가 다르면 완료하지 않고 관련 저장물도 남기지 않는다`() {
        val chatId = chatRepository.save(Chat.create(1, NOW)).id!!
        val answer = messageRepository.save(ChatMessage.answer(chatId, NOW).copy(attempt = 1))

        val completed = messageRepository.complete(
            answer.id!!,
            0,
            "늦은 답변",
            listOf(ChatMessageReference(answer.id!!, 10, 0, cited = true)),
            LATER,
        )

        assertFalse(completed)
        assertEquals(ChatMessageStatus.GENERATING, messageRepository.findById(answer.id!!)!!.status)
        assertEquals(emptyList(), messageRepository.findReferences(answer.id!!))
    }

    @Test
    fun `만드는 중이 아닌 답변은 실패로 바꾸지 않는다`() {
        val chatId = chatRepository.save(Chat.create(1, NOW)).id!!
        val answer = messageRepository.save(ChatMessage.answer(chatId, NOW))
        assertTrue(messageRepository.fail(answer.id!!, 0, ChatMessageFailCode.ERROR, LATER))

        assertFalse(messageRepository.fail(answer.id!!, 0, ChatMessageFailCode.ERROR, LATER))
        assertEquals(ChatMessageFailCode.ERROR, messageRepository.findById(answer.id!!)!!.failCode)
    }

    @Test
    fun `ERROR 로 실패한 답변을 다시 물으면 GENERATING 이 되고 관련 저장물이 지워진다`() {
        val chatId = chatRepository.save(Chat.create(1, NOW)).id!!
        val answer = messageRepository.save(failed(chatId, ChatMessageFailCode.ERROR))
        messageRepository.saveReferences(listOf(ChatMessageReference(answer.id!!, 10, 0, cited = true)))

        val retried = messageRepository.retry(answer.retry(LATER))

        assertTrue(retried)
        assertEquals(answer.retry(LATER), messageRepository.findById(answer.id!!))
        assertEquals(emptyList(), messageRepository.findReferences(answer.id!!))
    }

    @Test
    fun `이미 다시 물은 답변은 한 번 더 바꾸지 않는다`() {
        val chatId = chatRepository.save(Chat.create(1, NOW)).id!!
        val answer = messageRepository.save(failed(chatId, ChatMessageFailCode.ERROR))
        messageRepository.retry(answer.retry(LATER))

        assertFalse(messageRepository.retry(answer.retry(LATER)))
    }

    @Test
    fun `30초 넘게 만드는 중인 답변만 ERROR 로 끝낸다`() {
        val chatId = chatRepository.save(Chat.create(1, NOW)).id!!
        val stale = messageRepository.save(ChatMessage.answer(chatId, NOW))
        jdbcTemplate.update("update chat_message set updated_at = now() - interval '31 seconds' where id = ?", stale.id)
        val otherChat = chatRepository.save(Chat.create(2, NOW)).id!!
        val fresh = messageRepository.save(ChatMessage.answer(otherChat, NOW))
        jdbcTemplate.update("update chat_message set updated_at = now() - interval '10 seconds' where id = ?", fresh.id)

        val count = messageRepository.failStale()

        assertEquals(1, count)
        assertEquals(ChatMessageFailCode.ERROR, messageRepository.findById(stale.id!!)!!.failCode)
        assertEquals(ChatMessageStatus.GENERATING, messageRepository.findById(fresh.id!!)!!.status)
    }

    @Test
    fun `한 대화의 30초 지난 답변만 끝낸다`() {
        val chatId = chatRepository.save(Chat.create(1, NOW)).id!!
        val mine = messageRepository.save(ChatMessage.answer(chatId, NOW))
        val otherChat = chatRepository.save(Chat.create(2, NOW)).id!!
        val others = messageRepository.save(ChatMessage.answer(otherChat, NOW))
        jdbcTemplate.update("update chat_message set updated_at = now() - interval '31 seconds'")

        assertEquals(1, messageRepository.failStale(chatId))
        assertEquals(ChatMessageStatus.FAILED, messageRepository.findById(mine.id!!)!!.status)
        assertEquals(ChatMessageStatus.GENERATING, messageRepository.findById(others.id!!)!!.status)
    }

    @Test
    fun `한 대화의 30초가 지나지 않은 답변은 끝내지 않는다`() {
        val chatId = chatRepository.save(Chat.create(1, NOW)).id!!
        val fresh = messageRepository.save(ChatMessage.answer(chatId, NOW))
        jdbcTemplate.update("update chat_message set updated_at = now() - interval '10 seconds' where id = ?", fresh.id)

        val count = messageRepository.failStale(chatId)

        assertEquals(0, count)
        assertEquals(ChatMessageStatus.GENERATING, messageRepository.findById(fresh.id!!)!!.status)
    }

    @Test
    fun `관련 저장물은 지금 저장물 값으로 순서대로 읽는다`() {
        val chatId = chatRepository.save(Chat.create(1, NOW)).id!!
        val answerId = messageRepository.save(done(chatId, ChatMessageRole.ASSISTANT, "답변")).id!!
        val video = insertItem(1, "a", "https://youtu.be/abc", Platform.YOUTUBE, CollectLevel.AUTO)
        jdbcTemplate.update("update saved_item set title = '바뀐 제목', video_start_seconds = 90 where id = ?", video)
        val memo = insertItem(1, "b", "https://instagram.com/p/1", Platform.OTHER, CollectLevel.LINK_MEMO, memo = "릴스")
        val deleted = insertItem(1, "c")
        jdbcTemplate.update("update saved_item set deleted_at = ? where id = ?", java.sql.Timestamp.from(NOW), deleted)
        messageRepository.saveReferences(
            listOf(
                ChatMessageReference(answerId, video, 0, cited = true),
                ChatMessageReference(answerId, deleted, 2, cited = false),
                ChatMessageReference(answerId, memo, 1, cited = false),
            ),
        )

        val references = messageRepository.findAnswerReferences(listOf(answerId))

        assertEquals(
            listOf(
                ChatAnswerReference(
                    video,
                    "바뀐 제목",
                    NOW,
                    "https://youtu.be/abc?t=90",
                    cited = true,
                    memoOnly = false,
                    deleted = false,
                ),
                ChatAnswerReference(
                    memo,
                    "릴스",
                    NOW,
                    "https://instagram.com/p/1",
                    cited = false,
                    memoOnly = true,
                    deleted = false,
                ),
                ChatAnswerReference(deleted, null, NOW, null, cited = false, memoOnly = false, deleted = true),
            ),
            references[answerId],
        )
    }

    @Test
    fun `관련 저장물이 없는 답변은 결과에 없다`() {
        val chatId = chatRepository.save(Chat.create(1, NOW)).id!!
        val answerId = messageRepository.save(done(chatId, ChatMessageRole.ASSISTANT, "찾지 못했어요")).id!!

        assertEquals(emptyMap(), messageRepository.findAnswerReferences(listOf(answerId)))
        assertEquals(emptyMap(), messageRepository.findAnswerReferences(emptyList()))
    }

    private fun insertItem(
        memberId: Long,
        hash: String,
        url: String = "https://example.com/$hash",
        platform: Platform = Platform.OTHER,
        collectLevel: CollectLevel = CollectLevel.AUTO,
        memo: String? = null,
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

    private fun done(chatId: Long, role: ChatMessageRole, content: String) =
        ChatMessage(null, chatId, role, content, ChatMessageStatus.DONE, null, 0, NOW, NOW)

    private fun failed(chatId: Long, failCode: ChatMessageFailCode) =
        ChatMessage(null, chatId, ChatMessageRole.ASSISTANT, "", ChatMessageStatus.FAILED, failCode, 0, NOW, NOW)

    companion object {
        private val LATER: Instant = NOW.plusSeconds(10)
    }
}
