package com.depromeet.checkout.worker.schedule

import com.depromeet.checkout.core.item.ItemService
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Conditional
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/** 멈춘 저장물을 다시 챙긴다. 정리 전에 멈춘 저장물의 정리를 이어 가고, 벡터가 없거나 낡은 저장물의 벡터를 다시 만든다. */
@Component
@Conditional(SchedulerEnabledCondition::class)
class ItemRecoveryScheduler(private val itemService: ItemService) {
    @Scheduled(fixedDelayString = "\${item.stalled-item-resume-interval}")
    fun resumeStalledItems() {
        val count = itemService.resumeStalledItems()
        if (count > 0) log.info("정리 전에 멈춘 저장물의 정리를 이어 간다: count={}", count)
    }

    @Scheduled(fixedDelayString = "\${item.embedding-recreate-interval}")
    fun recreateEmbeddings() {
        val count = itemService.recreateEmbeddings()
        if (count > 0) log.info("벡터가 없거나 낡은 저장물의 벡터를 다시 만든다: count={}", count)
    }

    companion object {
        private val log = LoggerFactory.getLogger(ItemRecoveryScheduler::class.java)
    }
}
