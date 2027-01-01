package com.depromeet.checkout.core.chat

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.item.FakeSavedItemRepository
import com.depromeet.checkout.core.item.SavedItemEmbedding
import com.depromeet.checkout.core.item.itemSearchService
import com.depromeet.checkout.core.item.itemService
import com.depromeet.checkout.core.item.savedItem
import com.depromeet.checkout.core.llm.FakeEmbeddingClient
import com.depromeet.checkout.core.llm.LlmError
import com.depromeet.checkout.core.member.FakeMemberRepository
import com.depromeet.checkout.core.member.MemberAccountService
import com.depromeet.checkout.core.member.MemberConsentService
import com.depromeet.checkout.core.member.agreedMember
import com.depromeet.checkout.core.metric.BehaviorEvent
import com.depromeet.checkout.core.metric.BehaviorEventName
import com.depromeet.checkout.core.metric.BehaviorEventService
import com.depromeet.checkout.core.metric.FakeBehaviorEventRepository
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import kotlin.test.assertEquals

/** 채팅 답변이 완료로 저장될 때 남기는 `chat_question_sent`(docs/metrics.md). */
class ChatQuestionSentEventTest {
    private val clock = FixedClock(NOW)
    private val chatRepository = FakeChatRepository()
    private val messageRepository = FakeChatMessageRepository(chatRepository, clock)
    private val memberRepository = FakeMemberRepository()
    private val items = FakeSavedItemRepository()
    private val itemService = itemService(items, clock = clock)
    private val answerer = FakeChatAnswerer()
    private val events = FakeBehaviorEventRepository()
    private val service = ChatService(
        chatRepository,
        messageRepository,
        itemService,
        MemberConsentService(memberRepository),
        MemberAccountService(memberRepository),
        ChatWriteService(chatRepository, messageRepository, itemService, MemberAccountService(memberRepository)),
        FakeChatAnswerRunner(),
        clock,
    )
    private val answerService = ChatAnswerService(
        chatRepository,
        messageRepository,
        itemSearchService(
            items = items,
            embeddingClient = FakeEmbeddingClient(vectorOf = {
                floatArrayOf(1f, 0f)
            }),
            clock = clock,
        ),
        answerer,
        MemberConsentService(memberRepository),
        BehaviorEventService(events, clock),
        clock,
    )
    private var memberId = 0L

    @BeforeEach
    fun setUp() {
        memberId = memberRepository.save(agreedMember()).id!!
        items.put(savedItem(memberId = memberId))
    }

    @Test
    fun `답변이 완료로 저장되면 보여 준 관련 저장물 수와 함께 남긴다`() {
        searchable(10)
        searchable(20)
        answerer.cites(10)

        generate(ask())

        assertEquals(
            listOf(BehaviorEvent(BehaviorEventName.CHAT_QUESTION_SENT, memberId, mapOf("resultCount" to 2), NOW)),
            events.all(),
        )
    }

    @Test
    fun `기준값을 넘는 저장물이 없어 관련 저장물 없음으로 답해도 resultCount 0 으로 남긴다`() {
        generate(ask())

        assertEquals(listOf(mapOf("resultCount" to 0)), events.all().map { it.properties })
    }

    @Test
    fun `답변기가 쓴 저장물이 없어 관련 저장물 없음으로 답해도 resultCount 0 으로 남긴다`() {
        searchable(10)
        answerer.draft = { ChatAnswerDraft("찾지 못했어요.", emptyList()) }

        generate(ask())

        assertEquals(listOf(mapOf("resultCount" to 0)), events.all().map { it.properties })
    }

    @Test
    fun `개수나 순서를 묻는 질문에 정해진 문구로 답하면 관련 저장물 없음과 구분되게 남긴다`() {
        generate(service.ask(memberId, "내가 담아둔 게 모두 몇 개야?").answer.message)

        assertEquals(
            listOf(mapOf("resultCount" to 0, "unsupported" to "COUNT_ORDER")),
            events.all().map { it.properties },
        )
    }

    @Test
    fun `관련 저장물은 최대 5개라 resultCount 도 5 를 넘지 않는다`() {
        (1L..7L).forEach { searchable(it) }
        answerer.cites(1)

        generate(ask())

        assertEquals(listOf(mapOf("resultCount" to 5)), events.all().map { it.properties })
    }

    @Test
    fun `ERROR 로 실패한 답변은 남기지 않는다`() {
        searchable(10)
        answerer.failWith = IllegalStateException("LLM 실패")

        generate(ask())

        assertEquals(emptyList(), events.all())
    }

    @Test
    fun `결과 저장이 예외를 내 ERROR 로 끝난 답변은 남기지 않는다`() {
        searchable(10)
        answerer.cites(10)
        messageRepository.completeFailure = IllegalStateException("DB 오류")

        generate(ask())

        assertEquals(emptyList(), events.all())
    }

    @Test
    fun `LLM 사용량 상한으로 LIMIT_EXCEEDED 가 된 답변은 남기지 않는다`() {
        searchable(10)
        answerer.failWith = AppException(LlmError.LLM_LIMIT_EXCEEDED)

        generate(ask())

        assertEquals(emptyList(), events.all())
    }

    @Test
    fun `하루 질문 한도를 넘어 실행하지 않은 답변은 남기지 않는다`() {
        repeat(ChatDailyLimit.LIMIT) { generate(ask()) }
        val before = events.all().size

        val asked = service.ask(memberId, "한도 넘은 질문").answer.message

        assertEquals(ChatMessageFailCode.LIMIT_EXCEEDED, asked.failCode)
        assertEquals(before, events.all().size)
    }

    @Test
    fun `실패한 답변을 다시 물어 완료되면 질문 하나에 한 번만 남긴다`() {
        searchable(10)
        answerer.failWith = IllegalStateException("LLM 실패")
        val answer = ask()
        generate(answer)
        answerer.failWith = null
        answerer.cites(10)

        val retried = service.retry(memberId, answer.id!!).message.message
        generate(retried)
        // 같은 차례의 실행이 한 번 더 와도 이미 완료라 아무것도 하지 않는다.
        generate(retried)

        assertEquals(listOf(mapOf("resultCount" to 1)), events.all().map { it.properties })
    }

    @Test
    fun `30초가 지나 실패로 끝난 뒤 늦게 끝난 답변은 남기지 않는다`() {
        searchable(10)
        answerer.cites(10)
        val answer = ask()
        clock.advance(Duration.ofSeconds(31))
        assertEquals(1, answerService.failStale())

        generate(answer)

        assertEquals(emptyList(), events.all())
    }

    @Test
    fun `이벤트 기록에 실패해도 답변은 완료로 저장된다`() {
        searchable(10)
        answerer.cites(10, content = "답변 글")
        events.failing = true
        val answer = ask()

        generate(answer)

        val stored = messageRepository.findById(answer.id!!)!!
        assertEquals(ChatMessageStatus.DONE, stored.status)
        assertEquals("답변 글", stored.content)
    }

    private fun ask(): ChatMessage = service.ask(memberId, "질문").answer.message

    private fun generate(answer: ChatMessage) = answerService.generate(answer.id!!, answer.attempt)

    /** 질문 벡터(1, 0)와 같은 방향의 벡터가 있는 저장물. */
    private fun searchable(id: Long) {
        items.put(savedItem(id = id, memberId = memberId, summary = "요약"))
        items.saveEmbedding(SavedItemEmbedding(id, memberId, floatArrayOf(1f, 0f), "fake-embedding", 0, NOW))
    }

    companion object {
        private val NOW = Instant.parse("2026-12-05T03:00:00Z")
    }
}
