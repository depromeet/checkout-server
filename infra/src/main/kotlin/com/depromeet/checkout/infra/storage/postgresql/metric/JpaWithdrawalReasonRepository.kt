package com.depromeet.checkout.infra.storage.postgresql.metric

import com.depromeet.checkout.core.metric.WithdrawalReasonRecord
import com.depromeet.checkout.core.metric.WithdrawalReasonRepository
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional

@Repository
class JpaWithdrawalReasonRepository(private val withdrawalReasonJpaRepository: WithdrawalReasonJpaRepository) :
    WithdrawalReasonRepository {
    @Transactional
    override fun save(record: WithdrawalReasonRecord) {
        withdrawalReasonJpaRepository.save(record.toEntity())
    }
}

internal fun WithdrawalReasonRecord.toEntity() =
    WithdrawalReasonJpaEntity(id = null, reasons = reasons, withdrawnOn = withdrawnOn)
