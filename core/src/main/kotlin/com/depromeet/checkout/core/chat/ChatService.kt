package com.depromeet.checkout.core.chat

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.common.error.CommonError
import com.depromeet.checkout.core.item.ItemService
import com.depromeet.checkout.core.member.MemberAccountService
import com.depromeet.checkout.core.member.MemberConsentService
import com.depromeet.checkout.core.member.MemberRetentionExpiredListener
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Clock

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
    private val itemService: ItemService,
    private val consentService: MemberConsentService,
    private val memberAccountService: MemberAccountService,
    private val writer: ChatWriteService,
    private val runner: ChatAnswerRunner,
    private val clock: Clock,
) : MemberRetentionExpiredListener {
    fun current(memberId: Long, beforeId: Long?, limit: Int): ChatScreen {
        if (limit !in 1..PAGE_MAX) throw AppException(CommonError.INVALID_INPUT, "size=$limit")
        val now = clock.instant()
        val chat = chatRepository.findActive(memberId)
        chat?.let { messageRepository.failStaleInChat(it.id!!, log) }
        val page = chat?.let { messageRepository.findPage(it.id!!, beforeId, limit + 1) }.orEmpty()
        val lastId = chat?.let { messageRepository.findLast(it.id!!)?.id }
        return ChatScreen(
            chatId = chat?.id,
            savedItems = savedItemState(memberId),
            dailyLimit = messageRepository.dailyLimit(memberAccountService, memberId, now),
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
            dailyLimit = messageRepository.dailyLimit(memberAccountService, memberId, now),
        )
    }

    fun findMessage(memberId: Long, messageId: Long): ChatMessageDetail {
        val message = messageRepository.failStaleAndGet(chatRepository.findActive(memberId), memberId, messageId, log)
        return detail(memberId, message, messageRepository.findLast(message.chatId)?.id)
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

    private fun startIfGenerating(answer: ChatMessage) {
        if (answer.status == ChatMessageStatus.GENERATING) runner.start(answer.id!!, answer.attempt)
    }

    /**
     * 외부 AI 로 보낼 수 없는 회원(외부 AI 전송 동의 철회 등)은 저장물 정리가 멈춰 있으므로, 정리 전 · 정리 중 저장물이 있어도
     * hasProcessingItems 를 거짓으로 준다(PRD COMMON-03). 기준은 정리 작업이 멈추는 기준과 같다([MemberConsentService.isAiTransferAllowed]).
     */
    private fun savedItemState(memberId: Long): ChatSavedItemState {
        val state = itemService.memberState(memberId)
        return ChatSavedItemState(
            hasSavedItems = state.hasItems,
            hasProcessingItems = state.hasProcessingItems && consentService.isAiTransferAllowed(memberId),
        )
    }

    /** 탈퇴한 회원의 보관 기간이 끝나면 대화를 모두 없앤다(PRD COMMON-04). */
    override fun onMemberRetentionExpired(memberId: Long) = writer.purge(memberId)

    private fun detail(memberId: Long, message: ChatMessage, lastId: Long?) = ChatMessageDetail(
        message = views(listOf(message), lastId).single(),
        hasProcessingItems = savedItemState(memberId).hasProcessingItems,
        dailyLimit = messageRepository.dailyLimit(memberAccountService, memberId, clock.instant()),
    )

    private fun views(messages: List<ChatMessage>, lastId: Long?): List<ChatMessageView> {
        val doneAnswerIds = messages
            .filter { it.role == ChatMessageRole.ASSISTANT && it.status == ChatMessageStatus.DONE }
            .map { it.id!! }
        val references = answerReferences(doneAnswerIds)
        return messages.map { ChatMessageView(it, it.isRetryable(lastId), references[it.id].orEmpty()) }
    }

    /** 답변들의 관련 저장물에 지금 저장물 값을 붙인다. 답변마다 묻지 않고, 저장물 ID 를 모아 한 번에 묻는다. */
    private fun answerReferences(answerIds: List<Long>): Map<Long, List<ChatAnswerReference>> {
        val references = messageRepository.findReferences(answerIds)
        val items = itemService.summaries(references.map { it.savedItemId }.toSet())
        return references.groupBy({ it.chatMessageId }) { reference ->
            items[reference.savedItemId]?.let { ChatAnswerReference.of(it, reference.cited) }
        }.mapValues { (_, found) -> found.filterNotNull() }
    }

    companion object {
        const val PAGE_MAX = 100
        private val log = LoggerFactory.getLogger(ChatService::class.java)
    }
}
