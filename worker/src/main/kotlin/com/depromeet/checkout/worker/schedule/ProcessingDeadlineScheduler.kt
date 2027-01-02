package com.depromeet.checkout.worker.schedule

import com.depromeet.checkout.core.item.ItemService
import org.springframework.context.annotation.Conditional
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/**
 * 처음 정리 · 다시 정리의 마감(시작하고 5분, 요청하고 1시간 안에 시작)이 지나도 정리 완료가 되지 않은 저장물을 정리 실패(일시적 오류)로 끝낸다.
 * 웹이 정리 상태를 5초마다 확인하므로 같은 간격으로 돈다.
 */
@Component
@Conditional(SchedulerEnabledCondition::class)
class ProcessingDeadlineScheduler(private val itemService: ItemService) {
    @Scheduled(fixedDelayString = "\${item.processing-deadline-check-interval}")
    fun failOverdue() {
        itemService.failOverdueProcessing()
    }
}
