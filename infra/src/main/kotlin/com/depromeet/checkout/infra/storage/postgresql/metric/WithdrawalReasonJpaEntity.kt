package com.depromeet.checkout.infra.storage.postgresql.metric

import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.type.SqlTypes
import java.time.LocalDate
import java.util.UUID

/** `analytics` 스키마의 탈퇴 사유. 순번은 탈퇴한 순서를 드러내므로 [id] 는 무작위 값이다. */
@Entity
@Table(schema = "analytics", name = "withdrawal_reason")
class WithdrawalReasonJpaEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID?,
    @JdbcTypeCode(SqlTypes.JSON)
    val reasons: List<String>,
    val withdrawnOn: LocalDate,
)
