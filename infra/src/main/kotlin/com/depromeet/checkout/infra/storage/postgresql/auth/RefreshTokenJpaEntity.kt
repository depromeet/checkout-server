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
)
