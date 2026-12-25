package com.depromeet.checkout.infra.storage.postgresql.chat

import com.depromeet.checkout.core.chat.ChatAnswerService
import com.depromeet.checkout.core.chat.ChatMessage
import com.depromeet.checkout.core.chat.ChatMessageFailCode
import com.depromeet.checkout.core.chat.ChatMessageReference
import com.depromeet.checkout.core.chat.ChatMessageRepository
import com.depromeet.checkout.core.chat.ChatMessageRole
import com.depromeet.checkout.core.chat.ChatMessageStatus
import org.springframework.data.domain.Limit
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

@Repository
class JpaChatMessageRepository(
    private val messageJpaRepository: ChatMessageJpaRepository,
    private val referenceJpaRepository: ChatMessageReferenceJpaRepository,
) : ChatMessageRepository {
    @Transactional
    override fun save(message: ChatMessage): ChatMessage =
        messageJpaRepository.saveAndFlush(message.toEntity()).toDomain()

    override fun findById(id: Long): ChatMessage? = messageJpaRepository.findById(id).orElse(null)?.toDomain()

    override fun findByChatId(chatId: Long): List<ChatMessage> =
        messageJpaRepository.findByChatIdOrderById(chatId).map { it.toDomain() }

    override fun findPage(chatId: Long, beforeId: Long?, size: Int): List<ChatMessage> {
        val newestFirst = if (beforeId == null) {
            messageJpaRepository.findByChatIdOrderByIdDesc(chatId, Limit.of(size))
        } else {
            messageJpaRepository.findByChatIdAndIdLessThanOrderByIdDesc(chatId, beforeId, Limit.of(size))
        }
        return newestFirst.asReversed().map { it.toDomain() }
    }

    override fun findLast(chatId: Long): ChatMessage? =
        messageJpaRepository.findFirstByChatIdOrderByIdDesc(chatId)?.toDomain()

    override fun existsGenerating(chatId: Long): Boolean =
        messageJpaRepository.existsByChatIdAndStatus(chatId, ChatMessageStatus.GENERATING)

    override fun countAnswersSince(memberIds: Collection<Long>, since: Instant): Int =
        messageJpaRepository.countAnswers(memberIds, ChatMessageRole.ASSISTANT, COUNTED, since).toInt()

    @Transactional
    override fun saveReferences(references: List<ChatMessageReference>): List<ChatMessageReference> =
        referenceJpaRepository.saveAll(references.map { it.toEntity() }).map { it.toDomain() }

    override fun findReferences(chatMessageId: Long): List<ChatMessageReference> =
        referenceJpaRepository.findByChatMessageIdOrderBySortOrder(chatMessageId).map { it.toDomain() }

    override fun findReferences(chatMessageIds: Collection<Long>): List<ChatMessageReference> {
        if (chatMessageIds.isEmpty()) return emptyList()
        return referenceJpaRepository.findByChatMessageIdInOrderByChatMessageIdAscSortOrderAsc(chatMessageIds)
            .map { it.toDomain() }
    }

    @Transactional
    override fun complete(
        id: Long,
        attempt: Int,
        content: String,
        references: List<ChatMessageReference>,
        now: Instant,
    ): Boolean {
        val updated = messageJpaRepository.finishGenerating(id, attempt, ChatMessageStatus.DONE, content, null, now)
        if (updated == 0) return false
        referenceJpaRepository.saveAll(references.map { it.toEntity() })
        return true
    }

    @Transactional
    override fun fail(id: Long, attempt: Int, failCode: ChatMessageFailCode, now: Instant): Boolean =
        messageJpaRepository.finishGenerating(id, attempt, ChatMessageStatus.FAILED, "", failCode, now) == 1

    @Transactional
    override fun retry(retried: ChatMessage): Boolean {
        val id = requireNotNull(retried.id) { "저장한 답변만 다시 물을 수 있다" }
        if (messageJpaRepository.retry(id, retried.attempt, retried.updatedAt) == 0) return false
        referenceJpaRepository.deleteByChatMessage(id)
        return true
    }

    @Transactional
    override fun failStale(): Int = messageJpaRepository.failStale(STALE_SECONDS)

    @Transactional
    override fun failStale(chatId: Long): Int = messageJpaRepository.failStaleInChat(chatId, STALE_SECONDS)

    @Transactional
    override fun purge(chatIds: Collection<Long>): Int {
        if (chatIds.isEmpty()) return 0
        referenceJpaRepository.deleteByChatIds(chatIds)
        return messageJpaRepository.deleteByChatIds(chatIds)
    }

    companion object {
        private val COUNTED = listOf(ChatMessageStatus.DONE, ChatMessageStatus.GENERATING)
        private val STALE_SECONDS = ChatAnswerService.STALE_AFTER.toSeconds()
    }
}
