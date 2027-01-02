package com.depromeet.checkout.core.llm

import java.time.Instant

interface LlmUsageRepository {
    fun save(usage: LlmUsage): LlmUsage

    fun findById(id: Long): LlmUsage?

    /** [since] 이후(포함) [memberIds] 회원들이 [kind] 에 쓴 입력·출력 토큰 합. 없으면 0. 사용자별 상한 검사용이다. */
    fun sumTokensByMembersSince(memberIds: Collection<Long>, since: Instant, kind: LlmUsageKind): Long

    /** [since] 이후(포함) 모든 사용자가 [kind] 에 쓴 입력·출력 토큰 합. 없으면 0. 전체 상한 검사용이다. */
    fun sumTokensSince(since: Instant, kind: LlmUsageKind): Long
}
