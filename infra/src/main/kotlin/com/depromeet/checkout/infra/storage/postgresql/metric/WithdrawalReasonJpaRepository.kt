package com.depromeet.checkout.infra.storage.postgresql.metric

import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface WithdrawalReasonJpaRepository : JpaRepository<WithdrawalReasonJpaEntity, UUID>
