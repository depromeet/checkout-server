package com.depromeet.checkout.core.metric

import com.depromeet.checkout.core.common.KoreanDay
import com.depromeet.checkout.core.common.error.causeName
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Clock

/**
 * 탈퇴 사유를 회원과 연결하지 않고 남긴다(PRD COMMON-04, docs/metrics.md). 회원 번호를 받지 않는다.
 * 지표용 기록이라 실패해도 탈퇴를 막지 않는다. 부른 쪽 트랜잭션 안에서 실패해 함께 롤백되지 않게, 트랜잭션 밖에서 부른다.
 */
@Service
class WithdrawalReasonService(private val repository: WithdrawalReasonRepository, private val clock: Clock) {
    /** [reasons] 는 고른 사유 코드(하나 이상)다. */
    fun record(reasons: List<String>) {
        try {
            repository.save(WithdrawalReasonRecord(reasons, KoreanDay.date(clock.instant())))
        } catch (e: Exception) {
            // 같은 요청의 다른 로그에 회원 번호가 있을 수 있어 사유와 예외 메시지를 남기지 않는다.
            log.warn("탈퇴 사유를 남기지 못했다: cause={}", causeName(e))
        }
    }

    companion object {
        private val log = LoggerFactory.getLogger(WithdrawalReasonService::class.java)
    }
}
