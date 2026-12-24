package com.depromeet.checkout.infra.storage.postgresql.metric

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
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

    /**
     * 조회 없이 DELETE 한 문장으로 지운다. 이름 조건을 붙이면 (event_name, occurred_at) 인덱스를 쓸 수 있지만,
     * 코드에서 뺀 이름의 행이 지워지지 않고 남으므로 붙이지 않는다. 하루 한 번이라 테이블 전체를 읽어도 된다.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from BehaviorEventJpaEntity e where e.occurredAt < :before")
    fun deleteOccurredBefore(@Param("before") before: Instant): Int
}
