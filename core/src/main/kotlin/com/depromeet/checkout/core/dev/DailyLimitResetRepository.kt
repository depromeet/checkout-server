package com.depromeet.checkout.core.dev

import java.time.Instant

/**
 * 개발용. 한도는 그날이나 그 주에 만든 행 수로 세므로, 만든 시각을 앞으로 옮겨 센 횟수를 0으로 만든다.
 * 저장물은 [weekStart] 이후 것을 일주일, 정리 작업과 채팅 메시지는 [dayStart] 이후 것을 하루 옮긴다.
 * 운영에서는 부르지 않는다.
 */
interface DailyLimitResetRepository {
    fun reset(memberId: Long, dayStart: Instant, weekStart: Instant): DailyLimitResetResult
}
