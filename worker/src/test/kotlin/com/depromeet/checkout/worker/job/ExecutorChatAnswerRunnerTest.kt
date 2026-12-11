package com.depromeet.checkout.worker.job

import com.depromeet.checkout.core.chat.Chat
import com.depromeet.checkout.core.chat.ChatAnswerDraft
import com.depromeet.checkout.core.chat.ChatAnswerRequest
import com.depromeet.checkout.core.chat.ChatAnswerService
import com.depromeet.checkout.core.chat.ChatAnswerer
import com.depromeet.checkout.core.chat.ChatMessage
import com.depromeet.checkout.core.chat.ChatMessageFailCode
import com.depromeet.checkout.core.chat.ChatMessageStatus
import com.depromeet.checkout.core.chat.FakeChatMessageRepository
import com.depromeet.checkout.core.chat.FakeChatRepository
import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.common.awaitUntil
import com.depromeet.checkout.core.item.FakeSavedItemRepository
import com.depromeet.checkout.core.item.SavedItemEmbedding
import com.depromeet.checkout.core.item.itemService
import com.depromeet.checkout.core.item.savedItem
import com.depromeet.checkout.core.member.FakeMemberRepository
import com.depromeet.checkout.core.member.MemberConsentService
import com.depromeet.checkout.core.member.agreedMember
import com.depromeet.checkout.core.metric.BehaviorEventService
import com.depromeet.checkout.core.metric.FakeBehaviorEventRepository
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals

class ExecutorChatAnswerRunnerTest {
    private val clock = FixedClock(Instant.parse("2026-12-12T00:00:00Z"))
    private val chatRepository = FakeChatRepository()
    private val messageRepository = FakeChatMessageRepository(chatRepository, clock)
    private val release = CountDownLatch(1)
    private val asked = CopyOnWriteArrayList<String>()
    private val blockingAnswerer = object : ChatAnswerer {
        override fun answer(request: ChatAnswerRequest): ChatAnswerDraft {
            asked += request.question
            release.await(5, TimeUnit.SECONDS)
            return ChatAnswerDraft("답변", request.candidates.map { it.savedItemId })
        }
    }

    // 답변기까지 가도록 회원마다 검색에 걸리는 저장물을 하나씩 둔다.
    private val items = FakeSavedItemRepository().apply {
        listOf(1L, 2L).forEach { memberId ->
            val item = put(savedItem(memberId = memberId, summary = "요약"))
            saveEmbedding(
                SavedItemEmbedding(item.id!!, memberId, floatArrayOf(1f, 0f, 0f), "fake-embedding", 0, clock.instant()),
            )
        }
    }
    private val runner = ExecutorChatAnswerRunner(
        ChatAnswerService(
            chatRepository,
            messageRepository,
            itemService(items = items, clock = clock),
            blockingAnswerer,
            MemberConsentService(
                FakeMemberRepository().apply {
                    listOf(1L, 2L).forEach { save(agreedMember(id = it)) }
                },
            ),
            BehaviorEventService(FakeBehaviorEventRepository(), clock),
            clock,
        ),
        concurrency = 1,
        executor = Executors.newVirtualThreadPerTaskExecutor(),
    )

    @AfterEach
    fun tearDown() {
        release.countDown()
        runner.shutdown(Duration.ofSeconds(1))
    }

    @Test
    fun `시작한 답변을 다른 스레드에서 만든다`() {
        val answerId = generatingAnswer(memberId = 1, question = "질문")
        release.countDown()

        runner.start(answerId, 0)

        awaitUntil { messageRepository.findById(answerId)!!.status == ChatMessageStatus.DONE }
    }

    @Test
    fun `동시 실행 수를 넘은 답변은 앞의 답변이 끝날 때까지 기다린다`() {
        val first = generatingAnswer(memberId = 1, question = "첫 질문")
        val second = generatingAnswer(memberId = 2, question = "둘째 질문")

        runner.start(first, 0)
        runner.start(second, 0)
        awaitUntil { asked.isNotEmpty() }
        Thread.sleep(100)

        assertEquals(1, asked.size)
        release.countDown()
        awaitUntil { listOf(first, second).all { messageRepository.findById(it)!!.status == ChatMessageStatus.DONE } }
    }

    @Test
    fun `실행 칸을 기다리다 멈추면 기다리던 답변을 바로 ERROR 로 끝낸다`() {
        val first = generatingAnswer(memberId = 1, question = "첫 질문")
        val waiting = generatingAnswer(memberId = 2, question = "둘째 질문")
        runner.start(first, 0)
        awaitUntil { asked.isNotEmpty() }
        runner.start(waiting, 0)
        Thread.sleep(100)

        runner.shutdown(Duration.ofMillis(100))

        awaitUntil { messageRepository.findById(waiting)!!.status == ChatMessageStatus.FAILED }
        assertEquals(ChatMessageFailCode.ERROR, messageRepository.findById(waiting)!!.failCode)
    }

    private fun generatingAnswer(memberId: Long, question: String): Long {
        val chatId = chatRepository.save(Chat.create(memberId, clock.instant())).id!!
        messageRepository.save(ChatMessage.question(chatId, question, clock.instant()))
        return messageRepository.save(ChatMessage.answer(chatId, clock.instant())).id!!
    }
}
