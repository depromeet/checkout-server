package com.depromeet.checkout.core.chat

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.member.MemberAccountService
import org.slf4j.Logger
import java.time.Instant

// 지금 대화의 메시지 찾기, 멈춘 답변 끝내기, 하루 질문 한도 계산. [ChatService] 와 [ChatWriteService] 가 함께 쓴다.
// 대화를 잠글지는 부르는 쪽이 정한다. 읽기는 `findActive`, 바꾸기는 트랜잭션 안의 `lockActive` 로 읽은 대화를 넘긴다.

/**
 * [chat](회원의 지금 대화)에 있는 메시지. 대화가 없거나 그 대화의 메시지가 아니면 [ChatError.CHAT_MESSAGE_NOT_FOUND] 다.
 * 멈춘 답변을 먼저 실패로 끝내고 메시지를 읽는다. 순서를 바꾸면 이미 멈춘 답변을 만드는 중으로 돌려준다.
 */
internal fun ChatMessageRepository.failStaleAndGet(
    chat: Chat?,
    memberId: Long,
    messageId: Long,
    log: Logger,
): ChatMessage {
    if (chat == null) throw messageNotFound(memberId, messageId)
    failStaleInChat(chat.id!!, log)
    return findById(messageId)?.takeIf { it.chatId == chat.id } ?: throw messageNotFound(memberId, messageId)
}

/** 대화 하나의 멈춘 답변을 실패로 끝내고, 끝낸 것이 있으면 [log](부르는 클래스의 로거)에 남긴다. */
internal fun ChatMessageRepository.failStaleInChat(chatId: Long, log: Logger) {
    ChatAnswerService.logStale(log, chatId, failStale(chatId))
}

/** [memberId] 의 오늘 질문 한도. 탈퇴 뒤 같은 제공자 계정으로 다시 가입한 회원은 예전 회원의 질문도 센다([MemberAccountService]). */
internal fun ChatMessageRepository.dailyLimit(
    memberAccountService: MemberAccountService,
    memberId: Long,
    now: Instant,
): ChatDailyLimit = ChatDailyLimit.of(
    countAnswersSince(memberAccountService.sameAccountMemberIds(memberId), ChatDailyLimit.dayStart(now)),
    now,
)

private fun messageNotFound(memberId: Long, messageId: Long) =
    AppException(ChatError.CHAT_MESSAGE_NOT_FOUND, "memberId=$memberId, chatMessageId=$messageId")
