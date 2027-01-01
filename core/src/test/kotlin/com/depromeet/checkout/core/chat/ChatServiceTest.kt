package com.depromeet.checkout.core.chat

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.common.error.CommonError
import com.depromeet.checkout.core.item.FakeSavedItemRepository
import com.depromeet.checkout.core.item.ItemService
import com.depromeet.checkout.core.item.ItemType
import com.depromeet.checkout.core.item.ProcessStatus
import com.depromeet.checkout.core.item.SavedItem
import com.depromeet.checkout.core.item.SavedItemEmbedding
import com.depromeet.checkout.core.item.SavedItemRepository
import com.depromeet.checkout.core.item.itemSearchService
import com.depromeet.checkout.core.item.itemService
import com.depromeet.checkout.core.item.savedItem
import com.depromeet.checkout.core.llm.FakeEmbeddingClient
import com.depromeet.checkout.core.llm.LlmError
import com.depromeet.checkout.core.member.AuthError
import com.depromeet.checkout.core.member.FakeMemberRepository
import com.depromeet.checkout.core.member.Member
import com.depromeet.checkout.core.member.MemberAccountService
import com.depromeet.checkout.core.member.MemberConsentService
import com.depromeet.checkout.core.member.TermsAction
import com.depromeet.checkout.core.member.TermsAgreement
import com.depromeet.checkout.core.member.TermsType
import com.depromeet.checkout.core.member.signUpAgreed
import com.depromeet.checkout.core.member.withdrawAndSignUpAgain
import com.depromeet.checkout.core.metric.BehaviorEventService
import com.depromeet.checkout.core.metric.FakeBehaviorEventRepository
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import java.time.Duration
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@ExtendWith(OutputCaptureExtension::class)
class ChatServiceTest {
    private val clock = FixedClock(NOW)
    private val chatRepository = FakeChatRepository()
    private val messageRepository = FakeChatMessageRepository(chatRepository, clock)
    private val memberRepository = FakeMemberRepository()
    private val items = FakeSavedItemRepository()
    private val itemService = itemService(items, clock = clock)
    private val answerer = FakeChatAnswerer()
    private val runner = FakeChatAnswerRunner()
    private val service = chatServiceWith(itemService)
    private val embeddingClient = FakeEmbeddingClient(vectorOf = { floatArrayOf(1f, 0f) })
    private val itemSearchService = itemSearchService(items = items, embeddingClient = embeddingClient, clock = clock)
    private val answerService = answerServiceWith(memberRepository)
    private var memberId = 0L

    @BeforeEach
    fun setUp() {
        memberId = memberRepository.save(agreedMember()).id!!
        hasSavedItem(memberId)
    }

    // C-1 불러오기

    @Test
    fun `대화가 없으면 chatId 없이 빈 메시지를 준다`() {
        val screen = service.current(memberId, null, 50)

        assertNull(screen.chatId)
        assertEquals(emptyList(), screen.messages)
        assertFalse(screen.hasMore)
        assertEquals(ChatDailyLimit.of(0, NOW), screen.dailyLimit)
    }

    @Test
    fun `메시지를 limit 만큼 오래된 것부터 주고 더 앞이 있는지 알려 준다`() {
        val asked = (1..3).map { askAndComplete("질문 $it") }

        val screen = service.current(memberId, null, 4)

        assertEquals(asked.first().chatId, screen.chatId)
        assertEquals(
            asked.drop(1).flatMap {
                listOf(it.question.message.id, it.answer.message.id)
            },
            screen.messages.map { it.message.id },
        )
        assertTrue(screen.hasMore)
        assertFalse(service.current(memberId, screen.messages.first().message.id, 4).hasMore)
    }

    @Test
    fun `limit 은 1 이상 100 이하다`() {
        listOf(0, 101).forEach { limit ->
            val e = assertFailsWith<AppException> { service.current(memberId, null, limit) }
            assertEquals(CommonError.INVALID_INPUT, e.errorCode)
            assertEquals("size=$limit", e.detail)
        }
    }

    @Test
    fun `불러올 때 30초 넘게 만드는 중인 답변을 ERROR 실패로 끝낸다`() {
        val asked = service.ask(memberId, "질문")
        clock.advance(Duration.ofSeconds(31))

        val answer = service.current(memberId, null, 50).messages.last()

        assertEquals(asked.answer.message.id, answer.message.id)
        assertEquals(ChatMessageFailCode.ERROR, answer.message.failCode)
        assertTrue(answer.retryable)
    }

    @Test
    fun `완료된 답변에는 관련 저장물을 붙여 준다`() {
        searchable(10)
        items.put(items.findById(10)!!.copy(originalUrl = "https://example.com", createdAt = NOW))
        answerer.cites(10)

        askAndComplete("질문")

        assertEquals(listOf(reference(10)), service.current(memberId, null, 50).messages.last().references)
    }

    @Test
    fun `답변이 여럿이어도 관련 저장물의 지금 값은 한 번에 묻는다`() {
        searchable(10)
        searchable(20)
        answerer.cites(10)
        repeat(3) { askAndComplete("질문 $it") }
        val asked = mutableListOf<Set<Long>>()
        val counting = object : SavedItemRepository by items {
            override fun findByIds(ids: Collection<Long>): List<SavedItem> =
                items.findByIds(ids).also { asked += ids.toSet() }
        }

        val messages = chatServiceWith(itemService(counting, clock = clock)).current(memberId, null, 50).messages

        assertEquals(listOf(setOf(10L, 20L)), asked)
        assertEquals(3, messages.count { view -> view.references.map { it.savedItemId } == listOf(10L, 20L) })
    }

    // C-2 질문 보내기

    @Test
    fun `질문을 보내면 대화를 만들고 만드는 중인 답변을 커밋 뒤 실행한다`() {
        val asked = service.ask(memberId, "  회의록 어디 있지?  ")

        assertEquals(chatRepository.findActive(memberId)!!.id, asked.chatId)
        assertEquals("회의록 어디 있지?", asked.question.message.content)
        assertEquals(ChatMessageStatus.GENERATING, asked.answer.message.status)
        assertEquals(listOf(asked.answer.message.id!! to 0), runner.started)
        assertEquals(1, asked.dailyLimit.used)
    }

    @Test
    fun `질문이 비었거나 500자를 넘으면 INVALID_INPUT 이다`() {
        listOf("   ", "가".repeat(501)).forEach { content ->
            val e = assertFailsWith<AppException> { service.ask(memberId, content) }
            assertEquals(CommonError.INVALID_INPUT, e.errorCode)
        }
    }

    @Test
    fun `만드는 중인 답변이 있으면 질문을 보낼 수 없다`() {
        service.ask(memberId, "첫 질문")

        val e = assertFailsWith<AppException> { service.ask(memberId, "두 번째 질문") }

        assertEquals(ChatError.CHAT_ANSWER_IN_PROGRESS, e.errorCode)
    }

    @Test
    fun `저장물이 없으면 질문을 보낼 수 없고 대화도 만들지 않는다`() {
        items.all().forEach { items.delete(it.id!!, NOW) }

        val e = assertFailsWith<AppException> { service.ask(memberId, "질문") }

        assertEquals(ChatError.CHAT_NO_SAVED_ITEM, e.errorCode)
        assertNull(chatRepository.findActive(memberId))
    }

    @Test
    fun `탈퇴하고 같은 계정으로 다시 가입해도 오늘 질문 수를 이어 센다`() {
        memberId = memberRepository.signUpAgreed("kakao-1")
        hasSavedItem(memberId)
        repeat(ChatDailyLimit.LIMIT) { askAndComplete("질문 $it") }
        val after = memberRepository.withdrawAndSignUpAgain(memberId)
        hasSavedItem(after)

        val asked = service.ask(after, "다시 가입한 뒤 질문")

        assertEquals(ChatMessageFailCode.LIMIT_EXCEEDED, asked.answer.message.failCode)
        assertEquals(ChatDailyLimit.LIMIT, asked.dailyLimit.used)
    }

    @Test
    fun `하루 한도를 넘으면 질문과 LIMIT_EXCEEDED 답변을 남기고 실행하지 않는다`() {
        repeat(ChatDailyLimit.LIMIT) { askAndComplete("질문 $it") }
        runner.started.clear()

        val asked = service.ask(memberId, "한도 넘은 질문")

        assertEquals(ChatMessageFailCode.LIMIT_EXCEEDED, asked.answer.message.failCode)
        assertFalse(asked.answer.retryable)
        assertEquals(emptyList(), runner.started)
        assertEquals(ChatDailyLimit.LIMIT, asked.dailyLimit.used)
    }

    @Test
    fun `필수 약관 동의가 남은 회원은 질문을 보낼 수 없다`() {
        val notAgreed = memberRepository.save(Member.create("미동의", null, NOW)).id!!

        val e = assertFailsWith<AppException> { service.ask(notAgreed, "질문") }

        assertEquals(AuthError.AUTH_TERMS_AGREEMENT_REQUIRED, e.errorCode)
    }

    @Test
    fun `30초 넘게 멈춘 답변이 있어도 새 질문을 보낼 수 있다`() {
        service.ask(memberId, "멈춘 질문")
        clock.advance(Duration.ofSeconds(31))

        val asked = service.ask(memberId, "새 질문")

        assertEquals(ChatMessageStatus.GENERATING, asked.answer.message.status)
    }

    // C-3 답변 하나

    @Test
    fun `내 지금 대화의 메시지를 준다`() {
        val asked = service.ask(memberId, "질문")

        val detail = service.findMessage(memberId, asked.answer.message.id!!)

        assertEquals(asked.answer.message, detail.message.message)
        assertEquals(1, detail.dailyLimit.used)
    }

    @Test
    fun `새 대화를 시작한 뒤의 이전 메시지와 다른 회원의 메시지는 찾을 수 없다`() {
        val old = askAndComplete("질문")
        service.startNew(memberId)
        val other = memberRepository.save(agreedMember()).id!!
        hasSavedItem(other)
        val othersAnswer = service.ask(other, "남의 질문").answer.message.id!!

        listOf(old.answer.message.id!!, othersAnswer).forEach { id ->
            val e = assertFailsWith<AppException> { service.findMessage(memberId, id) }
            assertEquals(ChatError.CHAT_MESSAGE_NOT_FOUND, e.errorCode)
        }
    }

    // C-4 다시 묻기

    @Test
    fun `ERROR 로 실패한 마지막 답변을 다시 물으면 시도 번호를 올려 실행한다`() {
        val answerId = askAndFail("질문")
        runner.started.clear()

        val detail = service.retry(memberId, answerId)

        assertEquals(ChatMessageStatus.GENERATING, detail.message.message.status)
        assertEquals(listOf(answerId to 1), runner.started)
        assertEquals(1, detail.dailyLimit.used)
    }

    @Test
    fun `마지막이 아닌 실패 답변은 다시 물을 수 없다`() {
        val failed = askAndFail("질문")
        askAndComplete("다음 질문")

        val e = assertFailsWith<AppException> { service.retry(memberId, failed) }

        assertEquals(ChatError.CHAT_RETRY_NOT_ALLOWED, e.errorCode)
    }

    @Test
    fun `완료된 답변은 다시 물을 수 없다`() {
        val done = askAndComplete("질문").answer.message.id!!

        val e = assertFailsWith<AppException> { service.retry(memberId, done) }

        assertEquals(ChatError.CHAT_RETRY_NOT_ALLOWED, e.errorCode)
        assertEquals("chatMessageId=$done, answerStatus=DONE", e.detail)
    }

    @Test
    fun `하루 한도를 넘었으면 다시 묻기는 LIMIT_EXCEEDED 로 끝나고 실행하지 않는다`() {
        repeat(ChatDailyLimit.LIMIT) { askAndComplete("질문 $it") }
        val chatId = chatRepository.findActive(memberId)!!.id!!
        val failed = messageRepository.save(ChatMessage.answer(chatId, clock.instant())).id!!
        messageRepository.fail(failed, 0, ChatMessageFailCode.ERROR, clock.instant())
        runner.started.clear()

        val detail = service.retry(memberId, failed)

        assertEquals(ChatMessageFailCode.LIMIT_EXCEEDED, detail.message.message.failCode)
        assertEquals(emptyList(), runner.started)
    }

    @Test
    fun `필수 약관 동의가 남은 회원은 다시 물을 수 없다`() {
        val answerId = askAndFail("질문")
        memberRepository.appendTermsAgreements(
            memberId,
            listOf(TermsAgreement(TermsType.PRIVACY, TermsType.PRIVACY.currentVersion, TermsAction.WITHDRAWN, NOW)),
            NOW,
        )

        val e = assertFailsWith<AppException> { service.retry(memberId, answerId) }

        assertEquals(AuthError.AUTH_TERMS_AGREEMENT_REQUIRED, e.errorCode)
    }

    // C-5 새 대화

    @Test
    fun `새 대화를 시작하면 지금 대화를 지우고 그날 쓴 횟수는 그대로다`() {
        askAndComplete("질문")

        service.startNew(memberId)

        val screen = service.current(memberId, null, 50)
        assertNull(screen.chatId)
        assertEquals(1, screen.dailyLimit.used)
    }

    @Test
    fun `대화가 없어도 새 대화를 시작할 수 있다`() {
        service.startNew(memberId)
        service.startNew(memberId)

        assertNull(chatRepository.findActive(memberId))
    }

    @Test
    fun `만드는 중인 답변이 있으면 새 대화를 시작할 수 없다`() {
        service.ask(memberId, "질문")

        val e = assertFailsWith<AppException> { service.startNew(memberId) }

        assertEquals(ChatError.CHAT_ANSWER_IN_PROGRESS, e.errorCode)
    }

    // 답변 만들기

    @Test
    fun `답변을 만들면 답변 글과 관련 저장물을 답변에 쓴 것부터 저장한다`() {
        searchable(20)
        searchable(10)
        answerer.cites(10, content = "답변 글")
        val answer = service.ask(memberId, "질문").answer.message

        answerService.generate(answer.id!!, answer.attempt)

        assertEquals("답변 글", messageRepository.findById(answer.id!!)!!.content)
        val request = answerer.requests.single()
        assertEquals(memberId to "질문", request.memberId to request.question)
        assertEquals(
            listOf(
                ChatMessageReference(answer.id!!, 10, 0, cited = true),
                ChatMessageReference(answer.id!!, 20, 1, cited = false),
            ),
            messageRepository.findReferences(answer.id!!),
        )
    }

    @Test
    fun `답변기가 답변에 쓴 저장물을 하나도 주지 않으면 정해진 문구만 저장하고 관련 저장물은 없다`() {
        searchable(10)
        answerer.draft = { ChatAnswerDraft("찾지 못했어요.", emptyList()) }
        val answer = service.ask(memberId, "질문").answer.message

        answerService.generate(answer.id!!, answer.attempt)

        val stored = messageRepository.findById(answer.id!!)!!
        assertEquals(ChatMessageStatus.DONE, stored.status)
        assertEquals("모아둔 정보에서는 찾지 못했어요. 다른 질문으로 다시 찾아볼까요?", stored.content)
        assertEquals(emptyList(), messageRepository.findReferences(answer.id!!))
    }

    @Test
    fun `기준값을 넘는 저장물이 없으면 답변기를 부르지 않고 관련 저장물 없음으로 답한다`() {
        searchable(10, vector = floatArrayOf(0f, 1f))
        val answer = service.ask(memberId, "질문").answer.message

        answerService.generate(answer.id!!, answer.attempt)

        assertTrue(answerer.requests.isEmpty())
        val stored = messageRepository.findById(answer.id!!)!!
        assertEquals(ChatMessageStatus.DONE, stored.status)
        assertEquals(ChatAnswer.NOT_FOUND_CONTENT, stored.content)
        assertEquals(emptyList(), messageRepository.findReferences(answer.id!!))
    }

    @Test
    fun `개수나 순서를 묻는 질문은 질문 벡터와 답변기를 부르지 않고 정해진 문구로 답한다`() {
        searchable(10)
        val answer = service.ask(memberId, "내가 담아둔 게 모두 몇 개야?").answer.message

        answerService.generate(answer.id!!, answer.attempt)

        assertTrue(embeddingClient.requests.isEmpty())
        assertTrue(answerer.requests.isEmpty())
        val stored = messageRepository.findById(answer.id!!)!!
        assertEquals(ChatMessageStatus.DONE, stored.status)
        assertEquals(ChatAnswer.COUNT_ORDER_CONTENT, stored.content)
        assertEquals(emptyList(), messageRepository.findReferences(answer.id!!))
    }

    @Test
    fun `개수나 순서를 묻는 질문도 답변을 만들 때 외부 AI 전송 동의를 철회했으면 ERROR 로 끝낸다`() {
        val answer = service.ask(memberId, "내가 담아둔 게 모두 몇 개야?").answer.message
        withdrawAiTransfer()

        answerService.generate(answer.id!!, answer.attempt)

        val stored = messageRepository.findById(answer.id!!)!!
        assertEquals(ChatMessageStatus.FAILED, stored.status)
        assertEquals(ChatMessageFailCode.ERROR, stored.failCode)
    }

    @Test
    fun `다른 회원의 저장물과 지운 저장물은 답변기에 주지 않는다`() {
        searchable(10, owner = memberId + 100)
        searchable(20)
        items.delete(20, NOW)
        val answer = service.ask(memberId, "질문").answer.message

        answerService.generate(answer.id!!, answer.attempt)

        assertTrue(answerer.requests.isEmpty())
        assertEquals(ChatAnswer.NOT_FOUND_CONTENT, messageRepository.findById(answer.id!!)!!.content)
    }

    @Test
    fun `답변기에는 찾은 저장물을 최대 5개만 준다`() {
        (1L..7L).forEach { searchable(it) }
        answerer.cites(1)
        val answer = service.ask(memberId, "질문").answer.message

        answerService.generate(answer.id!!, answer.attempt)

        assertEquals(5, answerer.requests.single().candidates.size)
        assertEquals(5, messageRepository.findReferences(answer.id!!).size)
    }

    @Test
    fun `LLM 사용량 상한에 걸리면 LIMIT_EXCEEDED 로 끝낸다`() {
        searchable(10)
        answerer.failWith = AppException(LlmError.LLM_LIMIT_EXCEEDED)
        val answer = service.ask(memberId, "질문").answer.message

        answerService.generate(answer.id!!, answer.attempt)

        assertEquals(ChatMessageFailCode.LIMIT_EXCEEDED, messageRepository.findById(answer.id!!)!!.failCode)
    }

    @Test
    fun `답변기가 실패하면 ERROR 로 끝낸다`() {
        searchable(10)
        answerer.failWith = IllegalStateException("LLM 실패")
        val answer = service.ask(memberId, "질문").answer.message

        answerService.generate(answer.id!!, answer.attempt)

        assertEquals(ChatMessageFailCode.ERROR, messageRepository.findById(answer.id!!)!!.failCode)
    }

    @Test
    fun `답변을 만들 때 외부 AI 전송 동의를 철회했으면 질문 벡터 · 답변기 없이 ERROR 로 끝낸다`() {
        searchable(10)
        val answer = service.ask(memberId, "질문").answer.message
        withdrawAiTransfer()

        answerService.generate(answer.id!!, answer.attempt)

        assertTrue(embeddingClient.requests.isEmpty())
        assertTrue(answerer.requests.isEmpty())
        val stored = messageRepository.findById(answer.id!!)!!
        assertEquals(ChatMessageStatus.FAILED, stored.status)
        assertEquals(ChatMessageFailCode.ERROR, stored.failCode)
    }

    @Test
    fun `답변을 만들 때 회원 행이 없으면 질문 벡터 · 답변기 없이 ERROR 로 끝낸다`() {
        searchable(10)
        val answer = service.ask(memberId, "질문").answer.message

        answerServiceWith(FakeMemberRepository()).generate(answer.id!!, answer.attempt)

        assertTrue(embeddingClient.requests.isEmpty())
        assertTrue(answerer.requests.isEmpty())
        val stored = messageRepository.findById(answer.id!!)!!
        assertEquals(ChatMessageStatus.FAILED, stored.status)
        assertEquals(ChatMessageFailCode.ERROR, stored.failCode)
    }

    @Test
    fun `시도 번호가 지난 실행은 답변을 만들지 않는다`() {
        val answerId = askAndFail("질문")
        service.retry(memberId, answerId)
        answerer.requests.clear()

        answerService.generate(answerId, 0)

        assertEquals(emptyList(), answerer.requests)
        assertEquals(ChatMessageStatus.GENERATING, messageRepository.findById(answerId)!!.status)
    }

    @Test
    fun `30초가 지나 실패로 끝난 뒤 늦게 끝난 답변은 저장하지 않는다`() {
        val answer = service.ask(memberId, "질문").answer.message
        clock.advance(Duration.ofSeconds(31))
        assertEquals(1, answerService.failStale())
        searchable(10)
        answerer.cites(10, content = "늦은 답변")

        answerService.generate(answer.id!!, answer.attempt)

        val stored = messageRepository.findById(answer.id!!)!!
        assertEquals(ChatMessageStatus.FAILED, stored.status)
        assertEquals(emptyList(), messageRepository.findReferences(answer.id!!))
    }

    @Test
    fun `질문 벡터를 받는 사이 30초가 지나면 답변기를 부르지 않고 ERROR 로 끝낸다`() {
        searchable(10)
        embeddingClient.vectorOf = {
            clock.advance(Duration.ofSeconds(31))
            floatArrayOf(1f, 0f)
        }
        val answer = service.ask(memberId, "질문").answer.message

        answerService.generate(answer.id!!, answer.attempt)

        assertTrue(answerer.requests.isEmpty())
        val stored = messageRepository.findById(answer.id!!)!!
        assertEquals(ChatMessageStatus.FAILED, stored.status)
        assertEquals(ChatMessageFailCode.ERROR, stored.failCode)
    }

    @Test
    fun `질문 벡터를 받는 사이 다시 묻기로 시도가 바뀌면 답변기를 부르지 않는다`() {
        searchable(10)
        val answer = service.ask(memberId, "질문").answer.message
        var retried = false
        embeddingClient.vectorOf = {
            if (!retried) {
                retried = true
                messageRepository.fail(answer.id!!, answer.attempt, ChatMessageFailCode.ERROR, clock.instant())
                service.retry(memberId, answer.id!!)
            }
            floatArrayOf(1f, 0f)
        }

        answerService.generate(answer.id!!, answer.attempt)

        assertTrue(answerer.requests.isEmpty())
        val stored = messageRepository.findById(answer.id!!)!!
        assertEquals(ChatMessageStatus.GENERATING, stored.status)
        assertEquals(answer.attempt + 1, stored.attempt)
    }

    @Test
    fun `결과 저장이 예외를 내면 바로 ERROR 로 끝낸다`() {
        searchable(10)
        answerer.cites(10)
        messageRepository.completeFailure = IllegalStateException("DB 오류")
        val answer = service.ask(memberId, "질문").answer.message

        answerService.generate(answer.id!!, answer.attempt)

        val stored = messageRepository.findById(answer.id!!)!!
        assertEquals(ChatMessageStatus.FAILED, stored.status)
        assertEquals(ChatMessageFailCode.ERROR, stored.failCode)
    }

    @Test
    fun `실행하지 못한 답변을 ERROR 로 끝낸다`() {
        val answer = service.ask(memberId, "질문").answer.message

        answerService.abandon(answer.id!!, answer.attempt, InterruptedException())

        val stored = messageRepository.findById(answer.id!!)!!
        assertEquals(ChatMessageStatus.FAILED, stored.status)
        assertEquals(ChatMessageFailCode.ERROR, stored.failCode)
    }

    // 로그(.claude/rules/logging.md 채팅 답변 흐름)

    @Test
    fun `동의를 철회해 답변을 만들지 못하면 WARN 한 줄에 동의 거절이 원인으로 남는다`(output: CapturedOutput) {
        val answer = service.ask(memberId, "질문").answer.message
        withdrawAiTransfer()

        answerService.generate(answer.id!!, answer.attempt)

        val line = output.out.lines().single { "답변을 만들지 못했다" in it }
        assertTrue("code=ERROR, cause=AUTH_TERMS_AGREEMENT_REQUIRED" in line, line)
    }

    @Test
    fun `동의 거절로 답변을 만들지 못하면 거절 이유가 상세로 남는다`(output: CapturedOutput) {
        val answer = service.ask(memberId, "질문").answer.message
        withdrawAiTransfer()

        answerService.generate(answer.id!!, answer.attempt)

        val line = output.out.lines().single { "답변을 만들지 못했다" in it }
        assertTrue("detail=외부 AI 로 보낼 수 없는 회원이다: memberId=$memberId, reason=AI_TRANSFER_WITHDRAWN" in line, line)
    }

    @Test
    fun `회원 행이 없어 답변을 만들지 못하면 회원 없음이 원인으로 남는다`(output: CapturedOutput) {
        val answer = service.ask(memberId, "질문").answer.message

        answerServiceWith(FakeMemberRepository()).generate(answer.id!!, answer.attempt)

        val line = output.out.lines().single { "답변을 만들지 못했다" in it }
        assertTrue("cause=AUTH_UNAUTHORIZED, detail=회원이 없다: memberId=$memberId" in line, line)
    }

    @Test
    fun `답변기가 AppException 으로 실패하면 원인 코드와 상세를 담은 WARN 한 줄만 남긴다`(output: CapturedOutput) {
        searchable(10)
        answerer.failWith = AppException(LlmError.LLM_UNAVAILABLE, "Claude 호출이 실패했다: status=500")
        val answer = service.ask(memberId, "질문").answer.message

        answerService.generate(answer.id!!, answer.attempt)

        val line = output.out.lines().single { "답변을 만들지 못했다" in it }
        assertTrue("WARN" in line, line)
        assertTrue(
            "답변을 만들지 못했다: chatMessageId=${answer.id}, attempt=0, code=ERROR, cause=LLM_UNAVAILABLE, " +
                "detail=Claude 호출이 실패했다: status=500" in line,
            line,
        )
        assertFalse(output.out.lines().any { " ERROR " in it }, output.out)
    }

    @Test
    fun `LLM 사용량 상한에 걸린 답변 실패는 LIMIT_EXCEEDED 코드로 남긴다`(output: CapturedOutput) {
        searchable(10)
        answerer.failWith = AppException(LlmError.LLM_LIMIT_EXCEEDED, "scope=GLOBAL")
        val answer = service.ask(memberId, "질문").answer.message

        answerService.generate(answer.id!!, answer.attempt)

        val line = output.out.lines().single { "답변을 만들지 못했다" in it }
        val expected = "chatMessageId=${answer.id}, attempt=0, code=LIMIT_EXCEEDED, cause=LLM_LIMIT_EXCEEDED, " +
            "detail=scope=GLOBAL"
        assertTrue(expected in line, line)
    }

    @Test
    fun `답변기가 예상하지 못한 예외를 내면 WARN 에 더해 메시지를 뺀 스택의 ERROR 를 남긴다`(output: CapturedOutput) {
        searchable(10)
        answerer.failWith = IllegalStateException("question-marker")
        val answer = service.ask(memberId, "질문").answer.message

        answerService.generate(answer.id!!, answer.attempt)

        val warn = output.out.lines().single { "답변을 만들지 못했다" in it }
        assertTrue("WARN" in warn, warn)
        assertTrue(
            "chatMessageId=${answer.id}, attempt=0, code=ERROR, cause=IllegalStateException" in warn &&
                "detail=" !in warn,
            warn,
        )
        val error = output.out.lines().single { "답변을 만들다 예상하지 못한 예외가 났다" in it }
        assertTrue(" ERROR " in error, error)
        assertTrue(
            "답변을 만들다 예상하지 못한 예외가 났다: chatMessageId=${answer.id}, attempt=0, code=ERROR" in error,
            error,
        )
        assertTrue("MessageRemovedException: java.lang.IllegalStateException" in output.out, output.out)
        assertFalse("question-marker" in output.out, output.out)
    }

    @Test
    fun `결과 저장이 DB 예외를 내면 ERROR 와 메시지를 뺀 스택을 남긴다`(output: CapturedOutput) {
        searchable(10)
        answerer.cites(10)
        messageRepository.completeFailure = IllegalStateException("db-marker")
        val answer = service.ask(memberId, "질문").answer.message

        answerService.generate(answer.id!!, answer.attempt)

        val error = output.out.lines().single { "답변을 만들다 예상하지 못한 예외가 났다" in it }
        assertTrue(" ERROR " in error && "chatMessageId=${answer.id}, attempt=0, code=ERROR" in error, error)
        assertFalse("db-marker" in output.out, output.out)
    }

    @Test
    fun `차례가 지나 결과를 버린 답변은 chatMessageId 로 남긴다`(output: CapturedOutput) {
        val answer = service.ask(memberId, "질문").answer.message
        searchable(10)
        answerer.draft = {
            messageRepository.fail(answer.id!!, answer.attempt, ChatMessageFailCode.ERROR, clock.instant())
            ChatAnswerDraft("늦은 답변", listOf(10))
        }

        answerService.generate(answer.id!!, answer.attempt)

        val line = output.out.lines().single { "결과를 버린다" in it }
        assertTrue("INFO" in line, line)
        assertTrue("차례가 지난 답변이라 결과를 버린다: chatMessageId=${answer.id}, attempt=0" in line, line)
    }

    @Test
    fun `불러올 때 30초 넘게 멈춘 답변을 끝내면 대화 번호와 건수를 남긴다`(output: CapturedOutput) {
        val chatId = service.ask(memberId, "질문").chatId
        clock.advance(Duration.ofSeconds(31))

        service.current(memberId, null, 50)

        assertStaleLog(output, chatId)
    }

    @Test
    fun `메시지를 읽을 때 30초 넘게 멈춘 답변을 끝내면 대화 번호와 건수를 남긴다`(output: CapturedOutput) {
        val asked = service.ask(memberId, "질문")
        clock.advance(Duration.ofSeconds(31))

        service.findMessage(memberId, asked.answer.message.id!!)

        assertStaleLog(output, asked.chatId)
    }

    @Test
    fun `질문을 보낼 때 30초 넘게 멈춘 답변을 끝내면 대화 번호와 건수를 남긴다`(output: CapturedOutput) {
        val chatId = service.ask(memberId, "멈춘 질문").chatId
        clock.advance(Duration.ofSeconds(31))

        service.ask(memberId, "새 질문")

        assertStaleLog(output, chatId)
    }

    @Test
    fun `다시 물을 때 30초 넘게 멈춘 답변을 끝내면 대화 번호와 건수를 남긴다`(output: CapturedOutput) {
        val asked = service.ask(memberId, "질문")
        clock.advance(Duration.ofSeconds(31))

        service.retry(memberId, asked.answer.message.id!!)

        assertStaleLog(output, asked.chatId)
    }

    @Test
    fun `새 대화를 시작할 때 30초 넘게 멈춘 답변을 끝내면 대화 번호와 건수를 남긴다`(output: CapturedOutput) {
        val chatId = service.ask(memberId, "질문").chatId
        clock.advance(Duration.ofSeconds(31))

        service.startNew(memberId)

        assertStaleLog(output, chatId)
    }

    @Test
    fun `답변기를 부르기 전 30초가 지나 끝낸 답변은 대화 번호와 건수를 남긴다`(output: CapturedOutput) {
        searchable(10)
        embeddingClient.vectorOf = {
            clock.advance(Duration.ofSeconds(31))
            floatArrayOf(1f, 0f)
        }
        val asked = service.ask(memberId, "질문")

        answerService.generate(asked.answer.message.id!!, asked.answer.message.attempt)

        assertStaleLog(output, asked.chatId)
    }

    @Test
    fun `30초 넘게 멈춘 답변이 없으면 대화 단위 실패 처리 로그를 남기지 않는다`(output: CapturedOutput) {
        service.ask(memberId, "질문")

        service.current(memberId, null, 50)

        assertFalse("멈춘 답변을 실패로 끝냈다" in output.out, output.out)
    }

    @Test
    fun `실행하지 못하고 끝낸 답변은 원인 종류와 함께 WARN 으로 남긴다`(output: CapturedOutput) {
        val answer = service.ask(memberId, "질문").answer.message

        answerService.abandon(answer.id!!, answer.attempt, InterruptedException("interrupt-marker"))

        val line = output.out.lines().single { "실행하지 못한 답변을 실패로 끝냈다" in it }
        assertTrue("WARN" in line, line)
        assertTrue(
            "chatMessageId=${answer.id}, attempt=0, code=ERROR, cause=InterruptedException" in line,
            line,
        )
        assertFalse("interrupt-marker" in output.out, output.out)
    }

    private fun assertStaleLog(output: CapturedOutput, chatId: Long?) {
        val line = output.out.lines().single { "멈춘 답변을 실패로 끝냈다" in it }
        assertTrue("INFO" in line, line)
        assertTrue("멈춘 답변을 실패로 끝냈다: chatId=$chatId, count=1" in line, line)
    }

    private fun hasSavedItem(owner: Long, status: ProcessStatus = ProcessStatus.DONE) {
        items.put(savedItem(memberId = owner, processStatus = status))
    }

    /** 질문 벡터(1, 0)와 같은 방향의 벡터가 있는 저장물. [vector] 를 바꾸면 관련도가 달라진다. */
    private fun searchable(id: Long, owner: Long = memberId, vector: FloatArray = floatArrayOf(1f, 0f)) {
        items.put(savedItem(id = id, memberId = owner, summary = "요약"))
        items.saveEmbedding(SavedItemEmbedding(id, owner, vector, "fake-embedding", 0, NOW))
    }

    private fun askAndComplete(content: String): ChatAskResult {
        val asked = service.ask(memberId, content)
        answerService.generate(asked.answer.message.id!!, asked.answer.message.attempt)
        return asked
    }

    private fun askAndFail(content: String): Long {
        val answerId = service.ask(memberId, content).answer.message.id!!
        messageRepository.fail(answerId, 0, ChatMessageFailCode.ERROR, NOW)
        return answerId
    }

    @Test
    fun `외부 AI 전송 동의를 철회한 회원은 질문을 보낼 수 없다`() {
        withdrawAiTransfer()

        val e = assertFailsWith<AppException> { service.ask(memberId, "질문") }

        assertEquals(AuthError.AUTH_TERMS_AGREEMENT_REQUIRED, e.errorCode)
        assertEquals(emptyList(), runner.started)
    }

    @Test
    fun `외부 AI 전송 동의를 철회한 회원은 다시 물을 수 없다`() {
        val answerId = askAndFail("질문")
        withdrawAiTransfer()

        val e = assertFailsWith<AppException> { service.retry(memberId, answerId) }

        assertEquals(AuthError.AUTH_TERMS_AGREEMENT_REQUIRED, e.errorCode)
    }

    @Test
    fun `외부 AI 전송 동의를 철회해도 대화를 불러오고 메시지를 읽고 새 대화를 시작할 수 있다`() {
        val answerId = askAndFail("질문")
        withdrawAiTransfer()

        val screen = service.current(memberId, null, 50)
        service.findMessage(memberId, answerId)
        service.startNew(memberId)

        assertEquals(2, screen.messages.size)
    }

    @Test
    fun `정리 전 저장물이 있으면 불러오기와 메시지 읽기의 hasProcessingItems 가 참이다`() {
        val answerId = askAndFail("질문")
        hasSavedItem(memberId, ProcessStatus.PENDING)

        assertTrue(service.current(memberId, null, 50).savedItems.hasProcessingItems)
        assertTrue(service.findMessage(memberId, answerId).hasProcessingItems)
    }

    @Test
    fun `외부 AI 전송 동의를 철회했으면 정리 전 저장물이 있어도 불러오기의 hasProcessingItems 는 거짓이다`() {
        hasSavedItem(memberId, ProcessStatus.PENDING)
        withdrawAiTransfer()

        val screen = service.current(memberId, null, 50)

        assertFalse(screen.savedItems.hasProcessingItems)
        assertTrue(screen.savedItems.hasSavedItems)
    }

    @Test
    fun `외부 AI 전송 동의를 철회했으면 정리 전 저장물이 있어도 메시지 읽기의 hasProcessingItems 는 거짓이다`() {
        val answerId = askAndFail("질문")
        hasSavedItem(memberId, ProcessStatus.PENDING)
        withdrawAiTransfer()

        val detail = service.findMessage(memberId, answerId)

        assertFalse(detail.hasProcessingItems)
    }

    private fun chatServiceWith(itemService: ItemService) = ChatService(
        chatRepository,
        messageRepository,
        itemService,
        MemberConsentService(memberRepository),
        MemberAccountService(memberRepository),
        ChatWriteService(chatRepository, messageRepository, itemService, MemberAccountService(memberRepository)),
        runner,
        clock,
    )

    private fun answerServiceWith(members: FakeMemberRepository) = ChatAnswerService(
        chatRepository,
        messageRepository,
        itemSearchService,
        answerer,
        MemberConsentService(members),
        BehaviorEventService(FakeBehaviorEventRepository(), clock),
        clock,
    )

    private fun withdrawAiTransfer() {
        memberRepository.appendTermsAgreements(
            memberId,
            listOf(
                TermsAgreement(TermsType.AI_TRANSFER, TermsType.AI_TRANSFER.currentVersion, TermsAction.WITHDRAWN, NOW),
            ),
            NOW,
        )
    }

    private fun agreedMember() = Member.create("나현", null, NOW).copy(
        termsAgreements = TermsType.entries.map { TermsAgreement(it, it.currentVersion, TermsAction.AGREED, NOW) },
    )

    private fun reference(savedItemId: Long) = ChatAnswerReference(
        savedItemId,
        ItemType.LINK,
        "제목",
        NOW,
        "https://example.com",
        cited = true,
        memoOnly = false,
        deleted = false,
    )

    companion object {
        private val NOW = Instant.parse("2026-12-12T00:00:00Z")
    }
}
