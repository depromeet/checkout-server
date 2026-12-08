package com.depromeet.checkout.infra.storage.postgresql.metric

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant

interface BehaviorEventJpaRepository : JpaRepository<BehaviorEventJpaEntity, Long> {
    fun existsByEventNameAndMemberIdAndOccurredAtGreaterThanEqual(
        eventName: String,
        memberId: Long,
        occurredAt: Instant,
    ): Boolean

    /**
     * 같은 [key] 로 부른 다른 트랜잭션이 끝날 때까지 기다리는 잠금을 잡는다. 트랜잭션이 끝나면 풀린다.
     * 함수가 값을 돌려주지 않아(void) 글자로 바꿔 받는다.
     */
    @Query(value = "select cast(pg_advisory_xact_lock(hashtextextended(:key, 0)) as text)", nativeQuery = true)
    fun lockInTransaction(@Param("key") key: String): String?
}
