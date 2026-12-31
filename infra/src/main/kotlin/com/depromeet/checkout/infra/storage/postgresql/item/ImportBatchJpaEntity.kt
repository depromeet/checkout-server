package com.depromeet.checkout.infra.storage.postgresql.item

import com.depromeet.checkout.core.item.ItemType
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

/** 여러 개 한 번에 담은 기록. 끝난 시각과 확인한 시각만 조건부 UPDATE 로 남긴다. */
@Entity
@Table(name = "import_batch")
class ImportBatchJpaEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long?,
    val memberId: Long,
    val requestId: UUID,
    @Enumerated(EnumType.STRING)
    @Column(length = 20)
    val itemType: ItemType,
    val totalCount: Int,
    val duplicateCount: Int,
    val createdAt: Instant,
    val finishedAt: Instant?,
    val confirmedAt: Instant?,
)
