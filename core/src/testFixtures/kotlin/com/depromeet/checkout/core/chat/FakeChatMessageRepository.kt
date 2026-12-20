package com.depromeet.checkout.core.chat

import java.time.Clock
import java.time.Instant

/**
 * 메모리에 저장하는 [ChatMessageRepository]. 번호 발급, 유일 제약(대화마다 GENERATING 하나), 조건부 갱신을 실제 구현처럼 지킨다.
 * 30초 판정([ChatAnswerService.STALE_AFTER])의 "DB 시각"은 [clock] 이다. 관련 저장물의 지금 값은 [savedItems] 에 테스트가 넣는다.
 */
class FakeChatMessageRepository(private val chatRepository: ChatRepository, private val clock: Clock) :
    ChatMessageRepository {
    private val messages = sortedMapOf<Long, ChatMessage>()
    private val references = mutableListOf<ChatMessageReference>()
    private var sequence = 0L

    /** 저장물 id → 관련 저장물로 보일 값. [ChatAnswerReference.cited] 는 저장된 관련 저장물의 값으로 바뀐다. */
    val savedItems = mutableMapOf<Long, ChatAnswerReference>()

    /** 주면 [complete] 가 실제 구현의 DB 오류처럼 저장하지 않고 이 예외를 던진다. */
    var completeFailure: RuntimeException? = null

    /** 설정하면 [fail] 이 이 예외를 던진다. 실패 기록까지 실패한 경우를 흉내 낸다. */
    var failFailure: RuntimeException? = null

    override fun save(message: ChatMessage): ChatMessage {
        if (message.status == ChatMessageStatus.GENERATING) {
            check(!existsGenerating(message.chatId)) { "만드는 중인 답변 중복" }
        }
        val saved = message.copy(id = message.id ?: ++sequence)
        messages[saved.id!!] = saved
        return saved
    }

    override fun findById(id: Long): ChatMessage? = messages[id]

    override fun findByChatId(chatId: Long): List<ChatMessage> = messages.values.filter { it.chatId == chatId }

    override fun findPage(chatId: Long, beforeId: Long?, size: Int): List<ChatMessage> =
        findByChatId(chatId).filter { beforeId == null || it.id!! < beforeId }.takeLast(size)

    override fun findLast(chatId: Long): ChatMessage? = findByChatId(chatId).lastOrNull()

    override fun existsGenerating(chatId: Long): Boolean =
        messages.values.any { it.chatId == chatId && it.status == ChatMessageStatus.GENERATING }

    override fun countAnswersSince(memberIds: Collection<Long>, since: Instant): Int = messages.values.count {
        chatRepository.findById(it.chatId)?.memberId in memberIds &&
            it.role == ChatMessageRole.ASSISTANT &&
            it.status != ChatMessageStatus.FAILED &&
            !it.createdAt.isBefore(since)
    }

    override fun saveReferences(references: List<ChatMessageReference>): List<ChatMessageReference> {
        this.references += references
        return references
    }

    override fun findReferences(chatMessageId: Long): List<ChatMessageReference> =
        references.filter { it.chatMessageId == chatMessageId }.sortedBy { it.sortOrder }

    override fun findAnswerReferences(chatMessageIds: Collection<Long>): Map<Long, List<ChatAnswerReference>> =
        chatMessageIds.associateWith { id ->
            findReferences(id).map {
                checkNotNull(savedItems[it.savedItemId]) { "저장물 없음 ${it.savedItemId}" }.copy(cited = it.cited)
            }
        }.filterValues { it.isNotEmpty() }

    override fun complete(
        id: Long,
        attempt: Int,
        content: String,
        references: List<ChatMessageReference>,
        now: Instant,
    ): Boolean {
        completeFailure?.let { throw it }
        val message = generating(id, attempt) ?: return false
        messages[id] = message.copy(content = content, status = ChatMessageStatus.DONE, updatedAt = now)
        saveReferences(references)
        return true
    }

    override fun fail(id: Long, attempt: Int, failCode: ChatMessageFailCode, now: Instant): Boolean {
        failFailure?.let { throw it }
        val message = generating(id, attempt) ?: return false
        messages[id] =
            message.copy(content = "", status = ChatMessageStatus.FAILED, failCode = failCode, updatedAt = now)
        return true
    }

    override fun retry(retried: ChatMessage): Boolean {
        val current = messages[retried.id] ?: return false
        if (current.status != ChatMessageStatus.FAILED ||
            current.failCode != ChatMessageFailCode.ERROR ||
            current.attempt != retried.attempt - 1
        ) {
            return false
        }
        messages[retried.id!!] = retried
        references.removeIf { it.chatMessageId == retried.id }
        return true
    }

    override fun failStale(): Int = failStaleWhere { true }

    override fun failStale(chatId: Long): Int = failStaleWhere { it.chatId == chatId }

    private fun failStaleWhere(filter: (ChatMessage) -> Boolean): Int {
        val now = clock.instant()
        val stale = messages.values.filter {
            filter(it) &&
                it.status == ChatMessageStatus.GENERATING &&
                it.updatedAt.isBefore(now.minus(ChatAnswerService.STALE_AFTER))
        }
        stale.forEach { fail(it.id!!, it.attempt, ChatMessageFailCode.ERROR, now) }
        return stale.size
    }

    private fun generating(id: Long, attempt: Int): ChatMessage? =
        messages[id]?.takeIf { it.status == ChatMessageStatus.GENERATING && it.attempt == attempt }
}
