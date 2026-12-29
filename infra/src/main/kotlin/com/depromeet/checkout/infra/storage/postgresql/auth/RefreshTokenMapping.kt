package com.depromeet.checkout.infra.storage.postgresql.auth

import com.depromeet.checkout.core.auth.RefreshToken

internal fun RefreshToken.toEntity() = RefreshTokenJpaEntity(
    id = id,
    memberId = memberId,
    tokenHash = tokenHash,
    familyId = familyId,
    expiresAt = expiresAt,
    revokedAt = revokedAt,
    webFamilyId = webFamilyId,
)

internal fun RefreshTokenJpaEntity.toDomain() = RefreshToken(
    id = id,
    memberId = memberId,
    tokenHash = tokenHash,
    familyId = familyId,
    expiresAt = expiresAt,
    revokedAt = revokedAt,
    webFamilyId = webFamilyId,
)
