package com.depromeet.checkout.core.dev

import java.time.Instant

/**
 * 개발용. 하루 한도는 그날 만든 행 수로 세므로, 회원이 [since] 이후 만든 행의 생성 시각을 하루 앞으로 옮겨 그날 센 횟수를 0으로 만든다.
 * 운영에서는 부르지 않는다.
 */
interface DailyLimitResetRepository {
    fun reset(memberId: Long, since: Instant): DailyLimitResetResult
}
