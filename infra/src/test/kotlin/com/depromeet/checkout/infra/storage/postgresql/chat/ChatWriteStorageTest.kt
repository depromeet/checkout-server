package com.depromeet.checkout.infra.storage.postgresql.chat

import com.depromeet.checkout.core.chat.Chat
import com.depromeet.checkout.core.chat.ChatError
import com.depromeet.checkout.core.chat.ChatMessage
import com.depromeet.checkout.core.chat.ChatMessageRepository
import com.depromeet.checkout.core.chat.ChatMessageRole
import com.depromeet.checkout.core.chat.ChatRepository
import com.depromeet.checkout.core.chat.ChatWriteService
import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.item.CollectLevel
import com.depromeet.checkout.core.item.Platform
import com.depromeet.checkout.core.item.SavedItem
import com.depromeet.checkout.core.item.SavedItemRepository
import com.depromeet.checkout.infra.storage.postgresql.StorageTest
import com.depromeet.checkout.infra.storage.postgresql.transactionalProxy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.config.AutowireCapableBeanFactory
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * [ChatWriteService] 의 트랜잭션 · 잠금이 실제 DB 에서 걸리는지. 서비스는 Spring 이 만든 `@Transactional` 프록시로 부른다.
 * 서비스 테스트의 가짜 저장소는 잠금을 흉내 내지 않아 여기서 확인한다.
 */
class ChatWriteStorageTest : StorageTest() {
    @Autowired
    private lateinit var chatRepository: ChatRepository

    @Autowired
    private lateinit var messageRepository: ChatMessageRepository

    @Autowired
    private lateinit var savedItemRepository: SavedItemRepository

    @Autowired
    private lateinit var beanFactory: AutowireCapableBeanFactory

    /**
     * 먼저 잠근 요청이 "만드는 중 답변이 없다"를 확인한 뒤, 늦은 요청이 같은 확인을 마칠 때까지(최대 [WAIT_SECONDS]초) 기다렸다 저장한다.
     * 잠금이 트랜잭션 끝까지 유지되면 늦은 요청은 잠금에서 기다리다 먼저 요청의 답변을 보고 409 를 받는다.
     * 잠금이 바로 풀리면 늦은 요청도 확인을 통과해 답변이 둘 생긴다.
     */
    @Test
    fun `같은 회원이 동시에 물으면 하나만 GENERATING 답변을 만들고 나머지는 답변 중 오류를 받는다`() {
        insertItem(MEMBER_ID)
        val chatId = chatRepository.save(Chat.create(MEMBER_ID, NOW)).id!!
        val firstLocked = CountDownLatch(1)
        val secondChecked = CountDownLatch(1)
        val chats = object : ChatRepository by chatRepository {
            override fun lockOrCreateActive(memberId: Long, now: Instant): Chat =
                chatRepository.lockOrCreateActive(memberId, now).also { if (isFirst()) firstLocked.countDown() }
        }
        val messages = object : ChatMessageRepository by messageRepository {
            override fun existsGenerating(chatId: Long): Boolean = messageRepository.existsGenerating(chatId).also {
                if (isFirst()) secondChecked.await(WAIT_SECONDS, TimeUnit.SECONDS) else secondChecked.countDown()
            }
        }
        val service = beanFactory.transactionalProxy(ChatWriteService(chats, messages))
        // 30초 지난 답변 판정은 DB 시각(now())이 기준이라, 고정 시각 NOW 로 만든 답변은 늦은 요청이 실패로 끝내 버린다.
        val askedAt = Instant.now()
        val results = ConcurrentHashMap<String, Result<Pair<ChatMessage, ChatMessage>>>()

        val first = thread(name = FIRST) { results[FIRST] = runCatching { service.ask(MEMBER_ID, "질문 1", askedAt) } }
        assertTrue(firstLocked.await(10, TimeUnit.SECONDS))
        val second = thread(name = SECOND) { results[SECOND] = runCatching { service.ask(MEMBER_ID, "질문 2", askedAt) } }
        first.join(TimeUnit.SECONDS.toMillis(10))
        second.join(TimeUnit.SECONDS.toMillis(10))

        assertTrue(results.getValue(FIRST).isSuccess)
        val rejected = results.getValue(SECOND).exceptionOrNull()
        assertEquals(ChatError.CHAT_ANSWER_IN_PROGRESS, (rejected as? AppException)?.errorCode)
        assertEquals(1, countMessages(chatId, ChatMessageRole.ASSISTANT))
        assertEquals(1, countMessages(chatId, ChatMessageRole.USER))
    }

    @Test
    fun `답변 저장이 실패하면 질문도 남지 않는다`() {
        insertItem(MEMBER_ID)
        val chatId = chatRepository.save(Chat.create(MEMBER_ID, NOW)).id!!
        val messages = object : ChatMessageRepository by messageRepository {
            override fun save(message: ChatMessage): ChatMessage = if (message.role ==
                ChatMessageRole.ASSISTANT
            ) {
                error("답변 저장 실패(테스트)")
            } else {
                messageRepository.save(message)
            }
        }
        val service = beanFactory.transactionalProxy(ChatWriteService(chatRepository, messages))

        assertFailsWith<IllegalStateException> { service.ask(MEMBER_ID, "질문", NOW) }

        assertEquals(0, countMessages(chatId, ChatMessageRole.USER))
    }

    private fun isFirst() = Thread.currentThread().name == FIRST

    private fun countMessages(chatId: Long, role: ChatMessageRole): Int = jdbcTemplate.queryForObject(
        "select count(*) from chat_message where chat_id = ? and role = ?",
        Int::class.java,
        chatId,
        role.name,
    )!!

    private fun insertItem(memberId: Long) {
        val url = "https://example.com/a"
        savedItemRepository.insert(
            SavedItem.create(
                memberId = memberId,
                originalUrl = url,
                normalizedUrl = url,
                normalizedUrlHash = "a".repeat(64),
                platform = Platform.OTHER,
                collectLevel = CollectLevel.AUTO,
                memo = null,
                now = NOW,
            ),
        )
    }

    companion object {
        private const val MEMBER_ID = 1L
        private const val FIRST = "chat-ask-first"
        private const val SECOND = "chat-ask-second"
        private const val WAIT_SECONDS = 2L
    }
}
