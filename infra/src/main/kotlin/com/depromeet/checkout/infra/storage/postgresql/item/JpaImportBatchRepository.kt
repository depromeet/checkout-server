package com.depromeet.checkout.infra.storage.postgresql.item

import com.depromeet.checkout.core.item.ImportBatch
import com.depromeet.checkout.core.item.ImportBatchRepository
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

@Repository
class JpaImportBatchRepository(private val batchJpaRepository: ImportBatchJpaRepository) : ImportBatchRepository {
    @Transactional
    override fun insert(batch: ImportBatch): ImportBatch {
        require(batch.id == null) { "새 기록만 만든다" }
        return batchJpaRepository.save(batch.toEntity()).toDomain()
    }

    override fun findById(id: Long): ImportBatch? = batchJpaRepository.findById(id).orElse(null)?.toDomain()

    override fun findByRequestId(memberId: Long, requestId: UUID): ImportBatch? =
        batchJpaRepository.findByMemberIdAndRequestId(memberId, requestId)?.toDomain()

    override fun findUnfinished(memberId: Long): ImportBatch? =
        batchJpaRepository.findByMemberIdAndFinishedAtIsNull(memberId)?.toDomain()

    override fun findLatest(memberId: Long): ImportBatch? =
        batchJpaRepository.findFirstByMemberIdOrderByIdDesc(memberId)?.toDomain()

    @Transactional
    override fun finish(id: Long, now: Instant): Int = batchJpaRepository.finish(id, now)

    @Transactional
    override fun confirm(id: Long, now: Instant): Int = batchJpaRepository.confirm(id, now)

    @Transactional
    override fun purge(memberId: Long): Int = batchJpaRepository.deleteAllOfMember(memberId)
}

/** 회원으로 찾는 조회는 uk_import_batch_member_request, 끝나지 않은 것은 uk_import_batch_member_unfinished 를 탄다. */
interface ImportBatchJpaRepository : JpaRepository<ImportBatchJpaEntity, Long> {
    fun findByMemberIdAndRequestId(memberId: Long, requestId: UUID): ImportBatchJpaEntity?

    fun findByMemberIdAndFinishedAtIsNull(memberId: Long): ImportBatchJpaEntity?

    fun findFirstByMemberIdOrderByIdDesc(memberId: Long): ImportBatchJpaEntity?

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update ImportBatchJpaEntity b set b.finishedAt = :now where b.id = :id and b.finishedAt is null")
    fun finish(@Param("id") id: Long, @Param("now") now: Instant): Int

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        """
        update ImportBatchJpaEntity b set b.confirmedAt = :now
        where b.id = :id and b.finishedAt is not null and b.confirmedAt is null
        """,
    )
    fun confirm(@Param("id") id: Long, @Param("now") now: Instant): Int

    /** 탈퇴한 회원의 데이터를 지울 때만 쓴다. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from ImportBatchJpaEntity b where b.memberId = :memberId")
    fun deleteAllOfMember(@Param("memberId") memberId: Long): Int
}
