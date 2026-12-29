package com.depromeet.checkout.worker.schedule

import com.depromeet.checkout.core.auth.TokenService
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Conditional
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/** 만료되고 보관 기간([TokenService.EXPIRED_RETENTION])이 지난 리프레시 토큰 행을 주기적으로(기본 하루 한 번) 지운다. 실패하면 Spring 이 로그를 남기고 다음 주기에 다시 한다. */
@Component
@Conditional(SchedulerEnabledCondition::class)
class RefreshTokenCleanupScheduler(private val tokenService: TokenService) {
    @Scheduled(fixedDelayString = "\${auth.expired-refresh-token-cleanup-interval}")
    fun deleteExpired() {
        val deleted = tokenService.deleteExpiredRefreshTokens()
        log.info("만료된 리프레시 토큰 {}개 삭제", deleted)
    }

    companion object {
        private val log = LoggerFactory.getLogger(RefreshTokenCleanupScheduler::class.java)
    }
}
