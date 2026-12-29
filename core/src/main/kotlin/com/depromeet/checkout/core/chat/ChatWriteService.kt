package com.depromeet.checkout.core.chat

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.item.ItemService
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
    private val itemService: ItemService,
    private val memberAccountService: MemberAccountService,
) {
    /** 질문과 답변을 저장한다. 하루 한도를 넘었으면 답변은 LIMIT_EXCEEDED 로 저장한다. */
    @Transactional
    fun ask(memberId: Long, content: String, now: Instant): Pair<ChatMessage, ChatMessage> {
        if (!itemService.memberState(memberId).hasItems) {
            throw AppException(ChatError.CHAT_NO_SAVED_ITEM, "memberId=$memberId")
        }
        val chatId = chatRepository.lockOrCreateActive(memberId, now).id!!
        requireNotGenerating(chatId)

        val question = messageRepository.save(ChatMessage.question(chatId, content, now))
        val answer = if (messageRepository.dailyLimit(memberAccountService, memberId, now).canAsk()) {
            ChatMessage.answer(chatId, now)
        } else {
            ChatMessage.limitExceededAnswer(chatId, now)
        }
        return question to messageRepository.save(answer)
    }

    /** 실패한 답변을 다시 만들 상태로 바꾼다. 하루 한도를 넘었으면 LIMIT_EXCEEDED 로 끝낸다. 바뀐 답변을 돌려준다. */
    @Transactional
    fun retry(memberId: Long, messageId: Long, now: Instant): ChatMessage {
        val message = messageRepository.failStaleAndGet(chatRepository.lockActive(memberId), memberId, messageId, log)
        if (!message.isRetryable(messageRepository.findLast(message.chatId)?.id)) {
            throw AppException(
                ChatError.CHAT_RETRY_NOT_ALLOWED,
                "chatMessageId=$messageId, answerStatus=${message.status}",
            )
        }
        val canAsk = messageRepository.dailyLimit(memberAccountService, memberId, now).canAsk()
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

    /** 탈퇴한 회원의 대화를 지운 것까지 메시지 · 관련 저장물과 함께 모두 없앤다. 이미 없앴으면 아무것도 하지 않는다. */
    @Transactional
    fun purge(memberId: Long) {
        // 메시지에는 회원 번호가 없어, 대화를 없애기 전에 대화 ID 로 먼저 없앤다.
        messageRepository.purge(chatRepository.findIdsIncludingDeleted(memberId))
        chatRepository.purge(memberId)
    }

    /** 30초 넘게 멈춘 답변은 먼저 실패로 끝낸다. 예약 작업이 꺼져 있어도 막히지 않게 하기 위해서다. */
    private fun requireNotGenerating(chatId: Long) {
        messageRepository.failStaleInChat(chatId, log)
        if (messageRepository.existsGenerating(chatId)) {
            throw AppException(ChatError.CHAT_ANSWER_IN_PROGRESS, "chatId=$chatId")
        }
    }

    companion object {
        private val log = LoggerFactory.getLogger(ChatWriteService::class.java)
    }
}
