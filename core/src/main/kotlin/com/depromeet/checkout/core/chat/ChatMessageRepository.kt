package com.depromeet.checkout.core.chat

import java.time.Instant

/**
 * 답변의 상태는 [complete] · [fail] · [retry] · [failStale] 의 조건부 UPDATE 로만 바꾼다.
 * 조건(상태 · 시도 번호)이 맞지 않아 바뀐 행이 없으면 false 나 0 을 돌려준다.
 */
interface ChatMessageRepository {
    /** 같은 대화에 만드는 중(GENERATING)인 답변이 이미 있으면 유일 제약 위반으로 실패한다. */
    fun save(message: ChatMessage): ChatMessage

    fun findById(id: Long): ChatMessage?

    /** 대화의 메시지를 id 순서(오래된 것부터)로 돌려준다. */
    fun findByChatId(chatId: Long): List<ChatMessage>

    /** id 가 [beforeId] 보다 작은 메시지 중 최신 [size] 건을 오래된 것부터 돌려준다. [beforeId] 가 없으면 가장 최신부터다. */
    fun findPage(chatId: Long, beforeId: Long?, size: Int): List<ChatMessage>

    fun findLast(chatId: Long): ChatMessage?

    fun existsGenerating(chatId: Long): Boolean

    /** [memberIds] 회원들이 [since] 이후 만든 답변 중 DONE · GENERATING 인 것의 수. 지운 대화도 센다. */
    fun countAnswersSince(memberIds: Collection<Long>, since: Instant): Int

    fun saveReferences(references: List<ChatMessageReference>): List<ChatMessageReference>

    /** 답변의 관련 저장물을 [ChatMessageReference.sortOrder] 순서로 돌려준다. */
    fun findReferences(chatMessageId: Long): List<ChatMessageReference>

    /** 답변들의 관련 저장물을 한 번에 돌려준다. 답변마다 [ChatMessageReference.sortOrder] 순서다. */
    fun findReferences(chatMessageIds: Collection<Long>): List<ChatMessageReference>

    /** GENERATING 이고 시도 번호가 [attempt] 인 답변을 DONE 으로 바꾸고 관련 저장물을 함께 저장한다. */
    fun complete(id: Long, attempt: Int, content: String, references: List<ChatMessageReference>, now: Instant): Boolean

    /** GENERATING 이고 시도 번호가 [attempt] 인 답변을 FAILED 로 바꾼다. */
    fun fail(id: Long, attempt: Int, failCode: ChatMessageFailCode, now: Instant): Boolean

    /**
     * [retried] 는 [ChatMessage.retry] 로 만든 상태다. ERROR 실패이고 시도 번호가 하나 앞인 행만 바꾸고, 관련 저장물을 지운다.
     */
    fun retry(retried: ChatMessage): Boolean

    /** 30초 넘게 GENERATING 인 답변을 ERROR 로 끝낸다. 시각은 DB 시각이다. 바꾼 수를 돌려준다. */
    fun failStale(): Int

    /** [failStale] 을 한 대화에만 한다. 대화를 읽을 때 쓴다. */
    fun failStale(chatId: Long): Int

    /** 대화들의 메시지와 관련 저장물 행을 모두 없앤다. 탈퇴한 회원의 데이터를 지울 때만 부른다. 없앤 메시지 수를 돌려준다. */
    fun purge(chatIds: Collection<Long>): Int
}
