package com.depromeet.checkout.worker.schedule

import com.depromeet.checkout.core.item.ItemService
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Conditional
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/** 업로드만 하고 저장하지 않은 이미지와 지운 저장물의 이미지 · 썸네일을 매일 새벽에 지운다. 지우지 못한 것은 다음 날 다시 한다. */
@Component
@Conditional(SchedulerEnabledCondition::class)
class ItemImageCleanupScheduler(private val itemService: ItemService) {
    @Scheduled(cron = "\${item.image.cleanup-cron}", zone = "Asia/Seoul")
    fun removeImages() {
        val count = itemService.removeImages()
        if (count > 0) log.info("쓰지 않는 이미지를 지웠다: count={}", count)
    }

    companion object {
        private val log = LoggerFactory.getLogger(ItemImageCleanupScheduler::class.java)
    }
}
