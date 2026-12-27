package com.depromeet.checkout.worker.schedule

import com.depromeet.checkout.core.member.WithdrawnMemberCleanupService
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Conditional
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/**
 * 탈퇴한 지 30일이 지난 회원의 데이터를 매일 새벽(기본 02:30, 한국 시간)에 지운다.
 * 서버 스냅샷(03:00)과 DB 백업(03:30)보다 먼저 돌아 그날 백업부터 빠지게 한다.
 * 지우지 못했거나 그 시각에 떠 있지 않았으면 다음 날 다시 한다. 대상을 "30일이 지난 회원 모두"로 찾아 놓친 날의 회원도 들어 있다.
 */
@Component
@Conditional(SchedulerEnabledCondition::class)
class WithdrawnMemberCleanupScheduler(private val cleanupService: WithdrawnMemberCleanupService) {
    @Scheduled(cron = "\${member.withdrawn-member-cleanup-cron}", zone = "Asia/Seoul")
    fun deleteExpired() {
        val count = cleanupService.deleteExpired()
        if (count > 0) log.info("보관 기간이 지난 탈퇴 회원을 지웠다: count={}", count)
    }

    companion object {
        private val log = LoggerFactory.getLogger(WithdrawnMemberCleanupScheduler::class.java)
    }
}
