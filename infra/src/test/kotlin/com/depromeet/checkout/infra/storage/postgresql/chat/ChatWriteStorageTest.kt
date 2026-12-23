package com.depromeet.checkout.infra.storage.postgresql.chat

import com.depromeet.checkout.core.chat.Chat
import com.depromeet.checkout.core.chat.ChatError
import com.depromeet.checkout.core.chat.ChatMessage
import com.depromeet.checkout.core.chat.ChatMessageRepository
import com.depromeet.checkout.core.chat.ChatMessageRole
import com.depromeet.checkout.core.chat.ChatRepository
import com.depromeet.checkout.core.chat.ChatWriteService
import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.item.SavedItem
import com.depromeet.checkout.core.item.SavedItemRepository
import com.depromeet.checkout.core.item.itemService
import com.depromeet.checkout.core.link.CollectLevel
import com.depromeet.checkout.core.link.Platform
import com.depromeet.checkout.core.member.MemberAccountService
import com.depromeet.checkout.core.member.MemberRepository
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
    private lateinit var memberRepository: MemberRepository

    @Autowired
    private lateinit var beanFactory: AutowireCapableBeanFactory

    /**
     * 먼저 잠근 요청은 "만드는 중 답변이 없다"를 확인한 뒤 멈춘다. 늦은 요청이 잠금에서 기다리는 것(DB `pg_stat_activity`)이 보이거나
     * 늦은 요청도 같은 확인을 마치면 먼저 요청을 풀어 저장하게 한다. 시간 제한으로 순서를 맞추지 않아 느린 환경에서도 결과가 같다.
     * 잠금이 트랜잭션 끝까지 유지되면 늦은 요청은 잠금에서 기다리다 먼저 요청의 답변을 보고 409 를 받는다.
     * 잠금이 바로 풀리면 늦은 요청도 확인을 통과해 답변이 둘 생긴다.
     */
    @Test
    fun `같은 회원이 동시에 물으면 하나만 GENERATING 답변을 만들고 나머지는 답변 중 오류를 받는다`() {
        insertItem(MEMBER_ID)
        val chatId = chatRepository.save(Chat.create(MEMBER_ID, NOW)).id!!
        val firstLocked = CountDownLatch(1)
        val secondChecked = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val chats = object : ChatRepository by chatRepository {
            override fun lockOrCreateActive(memberId: Long, now: Instant): Chat =
                chatRepository.lockOrCreateActive(memberId, now).also { if (isFirst()) firstLocked.countDown() }
        }
        val messages = object : ChatMessageRepository by messageRepository {
            override fun existsGenerating(chatId: Long): Boolean = messageRepository.existsGenerating(chatId).also {
                if (isFirst()) releaseFirst.await(TIMEOUT_SECONDS, TimeUnit.SECONDS) else secondChecked.countDown()
            }
        }
        val service = beanFactory.transactionalProxy(
            ChatWriteService(chats, messages, itemService(savedItemRepository), MemberAccountService(memberRepository)),
        )
        val askedAt = dbNow()
        val results = ConcurrentHashMap<String, Result<Pair<ChatMessage, ChatMessage>>>()

        val first = thread(name = FIRST) { results[FIRST] = runCatching { service.ask(MEMBER_ID, "질문 1", askedAt) } }
        assertTrue(firstLocked.await(TIMEOUT_SECONDS, TimeUnit.SECONDS))
        val second = thread(name = SECOND) { results[SECOND] = runCatching { service.ask(MEMBER_ID, "질문 2", askedAt) } }
        assertTrue(awaitSecondBlockedOrChecked(secondChecked))
        releaseFirst.countDown()
        first.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS))
        second.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS))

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
        val service = beanFactory.transactionalProxy(
            ChatWriteService(
                chatRepository,
                messages,
                itemService(savedItemRepository),
                MemberAccountService(memberRepository),
            ),
        )

        assertFailsWith<IllegalStateException> { service.ask(MEMBER_ID, "질문", NOW) }

        assertEquals(0, countMessages(chatId, ChatMessageRole.USER))
    }

    private fun isFirst() = Thread.currentThread().name == FIRST

    /** 늦은 요청이 잠금을 기다리기 시작했거나 "만드는 중 답변" 확인을 마칠 때까지 기다린다. */
    private fun awaitSecondBlockedOrChecked(secondChecked: CountDownLatch): Boolean {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS)
        while (System.nanoTime() < deadline) {
            if (secondChecked.count == 0L || waitingOnLock() > 0) return true
            Thread.sleep(20)
        }
        return false
    }

    private fun waitingOnLock(): Int = jdbcTemplate.queryForObject(
        "select count(*) from pg_stat_activity where datname = current_database() and wait_event_type = 'Lock'",
        Int::class.java,
    )!!

    /** 30초 지난 답변 판정은 DB 시각(`now()`)이 기준이라, 질문 시각도 DB 시각으로 맞춘다. */
    private fun dbNow(): Instant =
        jdbcTemplate.queryForObject("select now()", java.sql.Timestamp::class.java)!!.toInstant()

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
        private const val TIMEOUT_SECONDS = 10L
    }
}
