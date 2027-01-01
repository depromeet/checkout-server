package com.depromeet.checkout.worker.schedule

import com.depromeet.checkout.core.item.ItemService
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Conditional
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/**
 * 멈춘 저장물을 다시 챙긴다. 정리 전에 멈춘 저장물의 정리를 이어 가고, 벡터가 없거나 낡은 저장물의 벡터를 다시 만든다.
 *
 * 저장물을 끝까지 훑어 오래 걸릴 수 있어 간격(fixedDelay) 대신 cron 으로 돈다. fixedDelay 작업은 스레드 하나를 나눠 써서 정리 5분 마감과 멈춘 답변
 * 정리가 밀린다. cron 작업은 저마다 다른 스레드에서 돈다. 앞 차례가 안 끝났는데 다음 차례가 와도 저장물마다 작업은 하나만 생긴다.
 */
@Component
@Conditional(SchedulerEnabledCondition::class)
class ItemRecoveryScheduler(private val itemService: ItemService) {
    @Scheduled(cron = "\${item.stalled-item-resume-cron}", zone = "Asia/Seoul")
    fun resumeStalledItems() {
        val count = itemService.resumeStalledItems()
        if (count > 0) log.info("정리 전에 멈춘 저장물의 정리를 이어 간다: count={}", count)
    }

    @Scheduled(cron = "\${item.embedding-recreate-cron}", zone = "Asia/Seoul")
    fun recreateEmbeddings() {
        val count = itemService.recreateEmbeddings()
        if (count > 0) log.info("벡터가 없거나 낡은 저장물의 벡터를 다시 만든다: count={}", count)
    }

    companion object {
        private val log = LoggerFactory.getLogger(ItemRecoveryScheduler::class.java)
    }
}
