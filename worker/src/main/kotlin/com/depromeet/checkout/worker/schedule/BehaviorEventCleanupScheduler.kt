package com.depromeet.checkout.worker.schedule

import com.depromeet.checkout.core.metric.BehaviorEventService
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Conditional
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/** 보관 기간(90일)이 지난 행동 이벤트를 주기적으로(기본 하루 한 번) 지운다. 실패하면 Spring 이 로그를 남기고 다음 주기에 다시 한다. */
@Component
@Conditional(SchedulerEnabledCondition::class)
class BehaviorEventCleanupScheduler(private val behaviorEventService: BehaviorEventService) {
    @Scheduled(fixedDelayString = "\${metric.expired-behavior-event-cleanup-interval}")
    fun deleteExpired() {
        val count = behaviorEventService.deleteExpired()
        if (count > 0) log.info("보관 기간이 지난 행동 이벤트를 지웠다: count={}", count)
    }

    companion object {
        private val log = LoggerFactory.getLogger(BehaviorEventCleanupScheduler::class.java)
    }
}
