package com.depromeet.checkout.worker.schedule

import com.depromeet.checkout.core.job.ProcessingJobService
import org.springframework.context.annotation.Conditional
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/** 차례를 기다리는 작업(여러 개 한 번에 담기 · 모두 다시 정리 · 자동으로 한 번 더 정리)을 끝난 만큼 이어서 발행한다. */
@Component
@Conditional(SchedulerEnabledCondition::class)
class WaitingJobScheduler(private val service: ProcessingJobService) {
    @Scheduled(fixedDelayString = "\${job.waiting-publish-interval}")
    fun publishWaiting() {
        service.publishWaiting()
    }
}
