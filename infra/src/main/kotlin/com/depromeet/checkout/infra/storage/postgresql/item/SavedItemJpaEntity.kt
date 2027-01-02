package com.depromeet.checkout.infra.storage.postgresql.item

import com.depromeet.checkout.core.item.Category
import com.depromeet.checkout.core.item.CategorySource
import com.depromeet.checkout.core.item.ImportSource
import com.depromeet.checkout.core.item.ItemFailReason
import com.depromeet.checkout.core.item.ProcessStatus
import com.depromeet.checkout.core.item.SaveRoute
import com.depromeet.checkout.core.link.CollectLevel
import com.depromeet.checkout.core.link.Platform
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.type.SqlTypes
import java.time.Instant
import java.util.UUID

/**
 * 삽입은 ON CONFLICT 네이티브 쿼리, 결과 저장·카테고리 수정은 조건부 UPDATE 로 한다([SavedItemJpaRepository]).
 * 엔티티를 읽어 고친 뒤 다시 저장하지 않는다.
 */
@Entity
@Table(name = "saved_item")
class SavedItemJpaEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long?,
    val memberId: Long,
    @Column(columnDefinition = "text")
    val originalUrl: String?,
    @Column(columnDefinition = "text")
    val normalizedUrl: String?,
    @Column(length = 64)
    val normalizedUrlHash: String?,
    @Enumerated(EnumType.STRING)
    @Column(length = 30)
    val platform: Platform,
    @Enumerated(EnumType.STRING)
    @Column(length = 20)
    val collectLevel: CollectLevel,
    @Column(length = 200)
    val memo: String?,
    val memoWrittenAt: Instant?,
    @Column(length = 500)
    val title: String?,
    @Column(length = 2048)
    val ogImageUrl: String?,
    @Enumerated(EnumType.STRING)
    @Column(length = 20)
    val processStatus: ProcessStatus,
    @Enumerated(EnumType.STRING)
    @Column(length = 30)
    val failCode: ItemFailReason?,
    @Enumerated(EnumType.STRING)
    @Column(length = 30)
    val category: Category?,
    @Enumerated(EnumType.STRING)
    @Column(length = 10)
    val categorySource: CategorySource?,
    @Column(columnDefinition = "text")
    val summary: String?,
    @JdbcTypeCode(SqlTypes.JSON)
    val categoryData: Map<String, String>?,
    @Column(length = 30)
    val promptVersion: String?,
    val confirmedAt: Instant?,
    val bookmarkedAt: Instant?,
    val videoStartSeconds: Int?,
    val version: Long,
    val createdAt: Instant,
    val updatedAt: Instant,
    val deletedAt: Instant?,
    val imageId: UUID?,
    @Column(length = 100)
    val thumbnailKey: String?,
    val viewCount: Int,
    val lastViewedAt: Instant?,
    @Enumerated(EnumType.STRING)
    @Column(length = 20)
    val saveRoute: SaveRoute,
    @Enumerated(EnumType.STRING)
    @Column(length = 30)
    val importSource: ImportSource?,
    val importBatchId: Long?,
)
