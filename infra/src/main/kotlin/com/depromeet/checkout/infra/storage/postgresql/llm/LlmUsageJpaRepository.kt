package com.depromeet.checkout.infra.storage.postgresql.llm

import com.depromeet.checkout.core.llm.LlmUsageKind
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import java.time.Instant

/** 저장물과 채팅을 가르는 조건. [LlmUsageKind.of] 와 같은 기준이다. */
private const val OF_KIND =
    "((:chat = true and u.chatMessageId is not null) or (:chat = false and u.chatMessageId is null))"

interface LlmUsageJpaRepository : JpaRepository<LlmUsageJpaEntity, Long> {
    // 인덱스 (member_id, created_at)를 탄다.
    @Query(
        "select coalesce(sum(cast(u.inputTokens as long) + u.outputTokens), 0) from LlmUsageJpaEntity u " +
            "where u.memberId in :memberIds and u.createdAt >= :since and " + OF_KIND,
    )
    fun sumTokensByMembersSince(memberIds: Collection<Long>, since: Instant, chat: Boolean): Long

    // 인덱스 (created_at)를 탄다.
    @Query(
        "select coalesce(sum(cast(u.inputTokens as long) + u.outputTokens), 0) from LlmUsageJpaEntity u " +
            "where u.createdAt >= :since and " + OF_KIND,
    )
    fun sumTokensSince(since: Instant, chat: Boolean): Long
}
