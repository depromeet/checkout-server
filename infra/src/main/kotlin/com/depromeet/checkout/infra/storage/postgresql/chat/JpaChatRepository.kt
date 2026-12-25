package com.depromeet.checkout.infra.storage.postgresql.chat

import com.depromeet.checkout.core.chat.Chat
import com.depromeet.checkout.core.chat.ChatRepository
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

@Repository
class JpaChatRepository(private val chatJpaRepository: ChatJpaRepository) : ChatRepository {
    @Transactional
    override fun save(chat: Chat): Chat = chatJpaRepository.saveAndFlush(chat.toEntity()).toDomain()

    override fun findById(id: Long): Chat? = chatJpaRepository.findById(id).orElse(null)?.toDomain()

    override fun findActive(memberId: Long): Chat? =
        chatJpaRepository.findByMemberIdAndDeletedAtIsNull(memberId)?.toDomain()

    @Transactional
    override fun lockActive(memberId: Long): Chat? = chatJpaRepository.lockActive(memberId)?.toDomain()

    @Transactional
    override fun lockOrCreateActive(memberId: Long, now: Instant): Chat {
        chatJpaRepository.insertActiveIfAbsent(memberId, now)
        return checkNotNull(chatJpaRepository.lockActive(memberId)) { "만든 대화가 없다 memberId=$memberId" }.toDomain()
    }

    @Transactional
    override fun delete(chatId: Long, now: Instant) {
        chatJpaRepository.markDeleted(chatId, now)
    }

    override fun findIdsIncludingDeleted(memberId: Long): List<Long> =
        chatJpaRepository.findIdsIncludingDeleted(memberId)

    @Transactional
    override fun purge(memberId: Long): Int = chatJpaRepository.deleteAllOfMember(memberId)
}
