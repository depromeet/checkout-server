package com.depromeet.checkout.infra.storage.postgresql.metric

import com.depromeet.checkout.core.metric.BehaviorEvent
import com.depromeet.checkout.core.metric.BehaviorEventRepository
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

@Repository
class JpaBehaviorEventRepository(private val behaviorEventJpaRepository: BehaviorEventJpaRepository) :
    BehaviorEventRepository {
    @Transactional
    override fun save(event: BehaviorEvent) {
        behaviorEventJpaRepository.save(event.toEntity())
    }

    /**
     * 있는지 보고 없으면 넣는다. 유일 제약이 없어 두 요청이 함께 "없음"을 보면 둘 다 넣을 수 있으므로, 회원 · 이벤트별 잠금을 먼저 잡아
     * 한 번에 하나만 확인하고 넣게 한다. 잠금은 커밋할 때 풀려, 기다리던 쪽은 앞서 넣은 행을 본다.
     */
    @Transactional
    override fun saveIfAbsentSince(event: BehaviorEvent, since: Instant): Boolean {
        behaviorEventJpaRepository.lockInTransaction("behavior_event:${event.eventName.code}:${event.memberId}")
        val exists = behaviorEventJpaRepository.existsByEventNameAndMemberIdAndOccurredAtGreaterThanEqual(
            event.eventName.code,
            event.memberId,
            since,
        )
        if (exists) return false
        behaviorEventJpaRepository.save(event.toEntity())
        return true
    }

    @Transactional
    override fun deleteOccurredBefore(before: Instant): Int = behaviorEventJpaRepository.deleteOccurredBefore(before)
}

internal fun BehaviorEvent.toEntity() = BehaviorEventJpaEntity(
    id = null,
    eventName = eventName.code,
    memberId = memberId,
    properties = properties.ifEmpty { null },
    occurredAt = occurredAt,
)
