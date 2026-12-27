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
    override fun replaceShareSession(token: RefreshToken): Int {
        val webFamilyId = checkNotNull(token.webFamilyId) { "공유 시트 토큰이 아니다" }
        val deleted = jpaRepository.deleteAllByWebFamilyId(webFamilyId)
        jpaRepository.saveAndFlush(token.toEntity())
        return deleted
    }

    @Transactional
    override fun deleteAllByMemberId(memberId: Long): Int = jpaRepository.deleteAllByMemberId(memberId)

    @Transactional
    override fun deleteLogin(familyId: UUID): Int = jpaRepository.deleteLogin(familyId)

    @Transactional
    override fun deleteLoginsStartedBefore(memberId: Long, time: Instant): Int =
        jpaRepository.deleteLoginsWithTokenExpiringBefore(memberId, time.plus(RefreshToken.VALIDITY))

    @Transactional
    override fun deleteExpired(time: Instant): Int = jpaRepository.deleteExpired(time)
}
