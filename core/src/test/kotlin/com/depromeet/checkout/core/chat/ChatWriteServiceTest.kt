package com.depromeet.checkout.core.chat

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.common.KoreanDay
import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.item.FakeSavedItemRepository
import com.depromeet.checkout.core.item.itemService
import com.depromeet.checkout.core.item.savedItem
import com.depromeet.checkout.core.member.FakeMemberRepository
import com.depromeet.checkout.core.member.MemberAccountService
import com.depromeet.checkout.core.member.signUpAgreed
import com.depromeet.checkout.core.member.withdrawAndSignUpAgain
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class ChatWriteServiceTest {
    private val clock = FixedClock(Instant.parse("2026-12-12T00:00:00Z"))
    private val chatRepository = FakeChatRepository()
    private val messageRepository = FakeChatMessageRepository(chatRepository, clock)
    private val memberRepository = FakeMemberRepository()
    private val items = FakeSavedItemRepository()
    private val writer = ChatWriteService(
        chatRepository,
        messageRepository,
        itemService(items, clock = clock),
        MemberAccountService(memberRepository),
    )
    private var memberId = 0L

    @BeforeEach
    fun setUp() {
        memberId = memberRepository.signUpAgreed("kakao-1")
        hasSavedItems(memberId)
    }

    @Test
    fun `대화가 없으면 다시 물을 메시지를 찾을 수 없다`() {
        assertNotFound(messageId = 1)
        assertNull(chatRepository.findActive(memberId))
    }

    @Test
    fun `다른 회원의 메시지는 다시 물을 수 없고 찾을 수 없다고 한다`() {
        val other = memberRepository.signUpAgreed("kakao-2")
        hasSavedItems(other)
        val othersAnswer = askAndFail(other)
        askAndFail(memberId)

        assertNotFound(othersAnswer)
    }

    @Test
    fun `새 대화를 시작하기 전의 메시지는 다시 물을 수 없고 찾을 수 없다고 한다`() {
        val old = askAndFail(memberId)
        writer.startNew(memberId, clock.instant())
        askAndFail(memberId)

        assertNotFound(old)
    }

    @Test
    fun `30초 넘게 멈춘 답변을 먼저 실패로 끝낸 뒤 읽어 바로 다시 물을 수 있다`() {
        val answer = writer.ask(memberId, "질문", clock.instant()).second
        clock.advance(Duration.ofSeconds(31))

        val retried = writer.retry(memberId, answer.id!!, clock.instant())

        assertEquals(ChatMessageStatus.GENERATING, retried.status)
        assertEquals(answer.attempt + 1, retried.attempt)
    }

    @Test
    fun `다시 가입한 회원이 다시 물을 때 예전 회원의 오늘 질문까지 세어 한도를 넘으면 LIMIT_EXCEEDED 로 끝낸다`() {
        repeat(ChatDailyLimit.LIMIT) { askAndComplete(memberId) }
        val again = memberRepository.withdrawAndSignUpAgain(memberId)
        val chatId = chatRepository.lockOrCreateActive(again, clock.instant()).id!!
        val failed = messageRepository.save(ChatMessage.answer(chatId, clock.instant())).id!!
        messageRepository.fail(failed, 0, ChatMessageFailCode.ERROR, clock.instant())

        val retried = writer.retry(again, failed, clock.instant())

        assertEquals(ChatMessageFailCode.LIMIT_EXCEEDED, retried.failCode)
    }

    @Test
    fun `어제 하루 한도를 다 썼어도 한국 시간 자정이 지나면 새 질문을 보낼 수 있다`() {
        repeat(ChatDailyLimit.LIMIT) { askAndComplete(memberId) }
        val overLimit = writer.ask(memberId, "질문", clock.instant()).second
        clock.advance(Duration.between(clock.instant(), KoreanDay.nextStart(clock.instant())))

        val today = writer.ask(memberId, "질문", clock.instant()).second

        assertEquals(ChatMessageFailCode.LIMIT_EXCEEDED, overLimit.failCode)
        assertEquals(ChatMessageStatus.GENERATING, today.status)
    }

    private fun assertNotFound(messageId: Long) {
        val e = assertFailsWith<AppException> { writer.retry(memberId, messageId, clock.instant()) }

        assertEquals(ChatError.CHAT_MESSAGE_NOT_FOUND, e.errorCode)
        assertEquals("memberId=$memberId, chatMessageId=$messageId", e.detail)
    }

    private fun askAndFail(asker: Long): Long {
        val answerId = writer.ask(asker, "질문", clock.instant()).second.id!!
        messageRepository.fail(answerId, 0, ChatMessageFailCode.ERROR, clock.instant())
        return answerId
    }

    private fun askAndComplete(asker: Long) {
        val answerId = writer.ask(asker, "질문", clock.instant()).second.id!!
        messageRepository.complete(answerId, 0, "답변", emptyList(), clock.instant())
    }

    private fun hasSavedItems(owner: Long) {
        items.put(savedItem(memberId = owner))
    }
}
