package com.depromeet.checkout.infra.storage.postgresql.auth

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

@Entity
@Table(name = "refresh_token")
class RefreshTokenJpaEntity(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long?,
    val memberId: Long,
    /** 원문이 아니라 SHA-256 해시다. */
    @Column(length = 64)
    val tokenHash: String,
    val familyId: UUID,
    val expiresAt: Instant,
    val revokedAt: Instant?,
    /** 공유 시트 토큰이 나온 웹 로그인의 [familyId]. 웹 토큰은 null 이다. */
    val webFamilyId: UUID?,
)
