package com.depromeet.checkout.core.chat

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.common.error.CommonError
import com.depromeet.checkout.core.member.MemberAccountService
import com.depromeet.checkout.core.member.MemberConsentService
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Instant

/**
 * 채팅 API(C-1 ~ C-5)와 답변 만들기. 회원마다 살아 있는 대화는 하나다.
 *
 * 답변은 질문을 저장한 트랜잭션이 커밋된 뒤 [ChatAnswerRunner] 가 같은 프로세스에서 [ChatAnswerService.generate] 로 만든다.
 * 30초 넘게 만드는 중인 답변은 읽을 때 여기서, 그 밖에는 예약 작업이 ERROR 로 끝낸다.
 */
@Service
class ChatService(
    private val chatRepository: ChatRepository,
    private val messageRepository: ChatMessageRepository,
    private val consentService: MemberConsentService,
    private val memberAccountService: MemberAccountService,
    private val writer: ChatWriteService,
    private val runner: ChatAnswerRunner,
    private val clock: Clock,
) {
    fun current(memberId: Long, beforeId: Long?, limit: Int): ChatScreen {
        if (limit !in 1..PAGE_MAX) throw AppException(CommonError.INVALID_INPUT, "limit=$limit")
        val now = clock.instant()
        val chat = chatRepository.findActive(memberId)
        chat?.let { failStale(it.id!!) }
        val page = chat?.let { messageRepository.findPage(it.id!!, beforeId, limit + 1) }.orEmpty()
        val lastId = chat?.let { messageRepository.findLast(it.id!!)?.id }
        return ChatScreen(
            chatId = chat?.id,
            savedItems = savedItemState(memberId),
            dailyLimit = dailyLimit(memberId, now),
            messages = views(page.takeLast(limit), lastId),
            hasMore = page.size > limit,
        )
    }

    fun ask(memberId: Long, content: String): ChatAskResult {
        if (!ChatMessage.isValidQuestion(
                content,
            )
        ) {
            throw AppException(CommonError.INVALID_INPUT, "length=${content.length}")
        }
        consentService.requireAiTransferAllowed(memberId)
        val now = clock.instant()
        val (question, answer) = writer.ask(memberId, content, now)
        startIfGenerating(answer)
        val (questionView, answerView) = views(listOf(question, answer), answer.id)
        return ChatAskResult(
            chatId = question.chatId,
            question = questionView,
            answer = answerView,
            hasProcessingItems = savedItemState(memberId).hasProcessingItems,
            dailyLimit = dailyLimit(memberId, now),
        )
    }

    fun findMessage(memberId: Long, messageId: Long): ChatMessageDetail {
        val chat = chatRepository.findActive(memberId) ?: throw notFound(memberId, messageId)
        failStale(chat.id!!)
        val message = messageRepository.findById(messageId)?.takeIf { it.chatId == chat.id }
            ?: throw notFound(memberId, messageId)
        return detail(memberId, message, messageRepository.findLast(chat.id)?.id)
    }

    fun retry(memberId: Long, messageId: Long): ChatMessageDetail {
        consentService.requireAiTransferAllowed(memberId)
        val retried = writer.retry(memberId, messageId, clock.instant())
        startIfGenerating(retried)
        return detail(memberId, retried, retried.id)
    }

    fun startNew(memberId: Long) {
        writer.startNew(memberId, clock.instant())
    }

    private fun failStale(chatId: Long) {
        ChatAnswerService.logStale(log, chatId, messageRepository.failStale(chatId))
    }

    private fun startIfGenerating(answer: ChatMessage) {
        if (answer.status == ChatMessageStatus.GENERATING) runner.start(answer.id!!, answer.attempt)
    }

    /**
     * 외부 AI 로 보낼 수 없는 회원(외부 AI 전송 동의 철회 등)은 저장물 정리가 멈춰 있으므로, 정리 전 · 정리 중 저장물이 있어도
     * hasProcessingItems 를 거짓으로 준다(PRD COMMON-03). 기준은 정리 작업이 멈추는 기준과 같다([MemberConsentService.isAiTransferAllowed]).
     */
    private fun savedItemState(memberId: Long): ChatSavedItemState {
        val state = chatRepository.findSavedItemState(memberId)
        if (!state.hasProcessingItems || consentService.isAiTransferAllowed(memberId)) return state
        return state.copy(hasProcessingItems = false)
    }

    private fun detail(memberId: Long, message: ChatMessage, lastId: Long?) = ChatMessageDetail(
        message = views(listOf(message), lastId).single(),
        hasProcessingItems = savedItemState(memberId).hasProcessingItems,
        dailyLimit = dailyLimit(memberId, clock.instant()),
    )

    private fun views(messages: List<ChatMessage>, lastId: Long?): List<ChatMessageView> {
        val doneAnswerIds = messages
            .filter { it.role == ChatMessageRole.ASSISTANT && it.status == ChatMessageStatus.DONE }
            .map { it.id!! }
        val references = messageRepository.findAnswerReferences(doneAnswerIds)
        return messages.map { ChatMessageView(it, it.isRetryable(lastId), references[it.id].orEmpty()) }
    }

    /** 탈퇴 뒤 같은 제공자 계정으로 다시 가입한 회원은 예전 회원의 질문도 센다([MemberAccountService]). */
    private fun dailyLimit(memberId: Long, now: Instant) = ChatDailyLimit.of(
        messageRepository.countAnswersSince(
            memberAccountService.sameAccountMemberIds(memberId),
            ChatDailyLimit.dayStart(now),
        ),
        now,
    )

    private fun notFound(memberId: Long, messageId: Long) =
        AppException(ChatError.CHAT_MESSAGE_NOT_FOUND, "memberId=$memberId, chatMessageId=$messageId")

    companion object {
        const val PAGE_MAX = 100
        private val log = LoggerFactory.getLogger(ChatService::class.java)
    }
}
