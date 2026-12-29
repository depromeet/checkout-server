package com.depromeet.checkout.core.metric

import java.time.Instant

/** 메모리에 이벤트를 쌓는 [BehaviorEventRepository]. [failing] 이 참이면 저장할 때 예외를 던진다(DB 장애 흉내). */
class FakeBehaviorEventRepository : BehaviorEventRepository {
    private val events = mutableListOf<BehaviorEvent>()
    var failing = false

    /** 테스트 확인용: [saveIfAbsentSince] 를 부른 횟수. */
    var saveIfAbsentCalls = 0
        private set

    override fun save(event: BehaviorEvent) {
        check(!failing) { "행동 이벤트 저장 실패(테스트)" }
        events += event
    }

    @Synchronized
    override fun saveIfAbsentSince(event: BehaviorEvent, since: Instant): Boolean {
        saveIfAbsentCalls++
        check(!failing) { "행동 이벤트 저장 실패(테스트)" }
        val exists = events.any {
            it.eventName == event.eventName && it.memberId == event.memberId && !it.occurredAt.isBefore(since)
        }
        if (!exists) events += event
        return !exists
    }

    @Synchronized
    override fun deleteOccurredBefore(before: Instant): Int {
        val sizeBefore = events.size
        events.removeAll { it.occurredAt.isBefore(before) }
        return sizeBefore - events.size
    }

    /** 테스트 확인용: 저장한 이벤트 전체. */
    @Synchronized
    fun all(): List<BehaviorEvent> = events.toList()
}
