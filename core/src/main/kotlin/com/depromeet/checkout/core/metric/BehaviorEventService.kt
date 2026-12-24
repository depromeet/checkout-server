package com.depromeet.checkout.core.metric

import com.depromeet.checkout.core.common.KoreanDay
import com.depromeet.checkout.core.common.error.causeName
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration

/**
 * 행동 이벤트를 남기고, 보관 기간이 지나면 지운다(docs/metrics.md). 지표용 기록이라 남기지 못해도 부른 쪽의 동작을 막지 않는다.
 * 트랜잭션을 걸지 않는다. 부른 쪽 트랜잭션 안에서 실패해 함께 롤백되지 않게, 트랜잭션 밖에서 부른다.
 */
@Service
class BehaviorEventService(private val repository: BehaviorEventRepository, private val clock: Clock) {
    fun record(eventName: BehaviorEventName, memberId: Long, properties: Map<String, Any>) {
        try {
            repository.save(BehaviorEvent(eventName, memberId, properties, clock.instant()))
        } catch (e: Exception) {
            logFailure(eventName, memberId, e)
        }
    }

    /**
     * [memberId] 의 한국 시간 오늘 첫 [eventName] 이면 속성 없이 남긴다. 오늘 것이 있다고 확인됐으면(지금 남겼거나 이미 있음) 참,
     * 남기지 못했으면 거짓이다. 거짓이면 부른 쪽이 다음에 다시 부른다.
     */
    fun recordFirstOfDay(eventName: BehaviorEventName, memberId: Long): Boolean {
        val now = clock.instant()
        return try {
            repository.saveIfAbsentSince(BehaviorEvent(eventName, memberId, emptyMap(), now), KoreanDay.start(now))
            true
        } catch (e: Exception) {
            logFailure(eventName, memberId, e)
            false
        }
    }

    /** 보관 기간([RETENTION])이 지난 이벤트를 지우고, 지운 수를 돌려준다. 딱 보관 기간이 된 이벤트는 남긴다. */
    fun deleteExpired(): Int = repository.deleteOccurredBefore(clock.instant().minus(RETENTION))

    private fun logFailure(eventName: BehaviorEventName, memberId: Long, e: Exception) {
        log.warn("행동 이벤트를 남기지 못했다: event={}, memberId={}, cause={}", eventName.code, memberId, causeName(e))
    }

    companion object {
        /** 행동 이벤트 보관 기간(PRD COMMON-07). 개인정보 처리방침에 알린 기간과 같아야 한다. */
        val RETENTION: Duration = Duration.ofDays(90)

        private val log = LoggerFactory.getLogger(BehaviorEventService::class.java)
    }
}
