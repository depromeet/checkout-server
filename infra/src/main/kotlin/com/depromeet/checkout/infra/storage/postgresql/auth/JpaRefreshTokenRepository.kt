package com.depromeet.checkout.infra.storage.postgresql.auth

import com.depromeet.checkout.core.auth.RefreshToken
import com.depromeet.checkout.core.auth.RefreshTokenRepository
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

@Repository
class JpaRefreshTokenRepository(private val jpaRepository: RefreshTokenJpaRepository) : RefreshTokenRepository {
    @Transactional
    override fun save(token: RefreshToken): RefreshToken = jpaRepository.saveAndFlush(token.toEntity()).toDomain()

    override fun findByTokenHash(tokenHash: String): RefreshToken? =
        jpaRepository.findByTokenHash(tokenHash)?.toDomain()

    @Transactional
    override fun revoke(id: Long, now: Instant): Boolean = jpaRepository.revoke(id, now) == 1

    @Transactional
    override fun delete(id: Long) {
        jpaRepository.deleteById(id)
    }

    @Transactional
    override fun deleteAllByMemberId(memberId: Long): Int = jpaRepository.deleteAllByMemberId(memberId)

    @Transactional
    override fun deleteAllByFamilyId(familyId: UUID): Int = jpaRepository.deleteAllByFamilyId(familyId)

    @Transactional
    override fun deleteExpired(now: Instant): Int = jpaRepository.deleteExpired(now)
}
