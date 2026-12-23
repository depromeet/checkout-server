package com.depromeet.checkout.core.chat

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.member.MemberAccountService
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

/**
 * 대화를 잠그고 함께 바꿔야 하는 일을 한 트랜잭션으로 묶는다. [ChatService] 와 따로 둔 것은 실행기 시작을 커밋 뒤에 하기 위해서다.
 * 같은 회원의 요청은 살아 있는 대화 행의 잠금(`for update`)으로 차례대로 처리된다.
 */
@Service
class ChatWriteService(
    private val chatRepository: ChatRepository,
    private val messageRepository: ChatMessageRepository,
    private val memberAccountService: MemberAccountService,
) {
    /** 질문과 답변을 저장한다. 하루 한도를 넘었으면 답변은 LIMIT_EXCEEDED 로 저장한다. */
    @Transactional
    fun ask(memberId: Long, content: String, now: Instant): Pair<ChatMessage, ChatMessage> {
        if (!chatRepository.findSavedItemState(memberId).hasSavedItems) {
            throw AppException(ChatError.CHAT_NO_SAVED_ITEM, "memberId=$memberId")
        }
        val chatId = chatRepository.lockOrCreateActive(memberId, now).id!!
        requireNotGenerating(chatId)

        val question = messageRepository.save(ChatMessage.question(chatId, content, now))
        val answer = if (dailyLimit(memberId, now).canAsk()) {
            ChatMessage.answer(chatId, now)
        } else {
            ChatMessage.limitExceededAnswer(chatId, now)
        }
        return question to messageRepository.save(answer)
    }

    /** 실패한 답변을 다시 만들 상태로 바꾼다. 하루 한도를 넘었으면 LIMIT_EXCEEDED 로 끝낸다. 바뀐 답변을 돌려준다. */
    @Transactional
    fun retry(memberId: Long, messageId: Long, now: Instant): ChatMessage {
        val chat = chatRepository.lockActive(memberId) ?: throw notFound(memberId, messageId)
        failStale(chat.id!!)
        val message = messageRepository.findById(messageId)?.takeIf { it.chatId == chat.id }
            ?: throw notFound(memberId, messageId)
        if (!message.isRetryable(messageRepository.findLast(chat.id)?.id)) {
            throw AppException(
                ChatError.CHAT_RETRY_NOT_ALLOWED,
                "chatMessageId=$messageId, answerStatus=${message.status}",
            )
        }
        val canAsk = dailyLimit(memberId, now).canAsk()
        val retried = message.retry(now)
        check(messageRepository.retry(retried)) { "잠근 대화의 답변을 다시 묻지 못했다: chatMessageId=$messageId" }
        if (!canAsk) messageRepository.fail(messageId, retried.attempt, ChatMessageFailCode.LIMIT_EXCEEDED, now)
        return checkNotNull(messageRepository.findById(messageId))
    }

    /** 지금 대화를 지운다. 대화가 없으면 아무것도 하지 않는다. */
    @Transactional
    fun startNew(memberId: Long, now: Instant) {
        val chat = chatRepository.lockActive(memberId) ?: return
        requireNotGenerating(chat.id!!)
        chatRepository.delete(chat.id, now)
    }

    /** 30초 넘게 멈춘 답변은 먼저 실패로 끝낸다. 예약 작업이 꺼져 있어도 막히지 않게 하기 위해서다. */
    private fun requireNotGenerating(chatId: Long) {
        failStale(chatId)
        if (messageRepository.existsGenerating(chatId)) {
            throw AppException(ChatError.CHAT_ANSWER_IN_PROGRESS, "chatId=$chatId")
        }
    }

    private fun failStale(chatId: Long) {
        ChatAnswerService.logStale(log, chatId, messageRepository.failStale(chatId))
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
        private val log = LoggerFactory.getLogger(ChatWriteService::class.java)
    }
}
