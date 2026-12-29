package com.depromeet.checkout.infra.storage.postgresql.item

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

/** 올린 이미지. 삽입과 삭제만 하고 고치지 않는다. */
@Entity
@Table(name = "item_image")
class ItemImageJpaEntity(
    @Id
    val id: UUID,
    val memberId: Long,
    @Column(length = 100)
    val imageKey: String,
    @Column(length = 64)
    val contentHash: String,
    val createdAt: Instant,
)

interface ItemImageJpaRepository : JpaRepository<ItemImageJpaEntity, UUID> {
    fun findByMemberId(memberId: Long): List<ItemImageJpaEntity>

    /** 없는 행이어도 오류가 아니다. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from ItemImageJpaEntity i where i.id = :id")
    fun deleteRow(@Param("id") id: UUID): Int
}
