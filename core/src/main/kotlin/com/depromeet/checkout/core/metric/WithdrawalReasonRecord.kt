package com.depromeet.checkout.core.metric

import java.time.LocalDate

/**
 * 탈퇴 한 번에 고른 사유. PRD COMMON-04 에 따라 계정과 연결하지 않는다.
 * 회원 번호와 정확한 시각을 넣지 않는다. 시각이 있으면 회원의 탈퇴 시각과 맞춰 누구인지 찾을 수 있다.
 */
data class WithdrawalReasonRecord(
    /** 고른 사유 코드. 하나 이상이다. */
    val reasons: List<String>,
    /** 탈퇴한 한국 시간 날짜. */
    val withdrawnOn: LocalDate,
) {
    init {
        require(reasons.isNotEmpty()) { "탈퇴 사유가 없다" }
    }
}
