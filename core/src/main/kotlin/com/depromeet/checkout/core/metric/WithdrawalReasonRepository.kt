package com.depromeet.checkout.core.metric

interface WithdrawalReasonRepository {
    fun save(record: WithdrawalReasonRecord)
}
