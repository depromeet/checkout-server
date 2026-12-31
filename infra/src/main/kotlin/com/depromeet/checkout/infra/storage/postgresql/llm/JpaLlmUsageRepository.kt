package com.depromeet.checkout.infra.storage.postgresql.llm

import com.depromeet.checkout.core.llm.LlmUsage
import com.depromeet.checkout.core.llm.LlmUsageKind
import com.depromeet.checkout.core.llm.LlmUsageRepository
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

@Repository
class JpaLlmUsageRepository(private val llmUsageJpaRepository: LlmUsageJpaRepository) : LlmUsageRepository {
    @Transactional
    override fun save(usage: LlmUsage): LlmUsage = llmUsageJpaRepository.save(usage.toEntity()).toDomain()

    override fun findById(id: Long): LlmUsage? = llmUsageJpaRepository.findById(id).orElse(null)?.toDomain()

    override fun sumTokensByMembersSince(memberIds: Collection<Long>, since: Instant, kind: LlmUsageKind): Long =
        llmUsageJpaRepository.sumTokensByMembersSince(memberIds, since, chat = kind == LlmUsageKind.CHAT)

    override fun sumTokensSince(since: Instant, kind: LlmUsageKind): Long = llmUsageJpaRepository.sumTokensSince(
        since,
        chat =
        kind == LlmUsageKind.CHAT,
    )
}
