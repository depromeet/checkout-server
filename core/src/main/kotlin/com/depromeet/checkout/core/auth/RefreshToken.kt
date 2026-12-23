package com.depromeet.checkout.core.auth

import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * 저장된 리프레시 토큰. [tokenHash] 는 원문의 SHA-256 해시(16진수 64자)다. 원문은 발급할 때 한 번만 내보내고 저장하지 않는다.
 * [familyId] 는 한 번의 로그인에서 시작된 토큰 묶음이다. 재발급한 토큰은 쓰던 토큰의 값을 물려받는다.
 */
data class RefreshToken(
    val id: Long?,
    val memberId: Long,
    val tokenHash: String,
    val familyId: UUID,
    /** 만료될 시각. */
    val expiresAt: Instant,
    val revokedAt: Instant?,
) {
    init {
        require(tokenHash.length == HASH_LENGTH) { "토큰 해시는 ${HASH_LENGTH}자다" }
    }

    companion object {
        const val HASH_LENGTH = 64
        val VALIDITY: Duration = Duration.ofDays(14)

        /** 지금 발급한 토큰. 발급 뒤 [VALIDITY] 가 지나면 만료된다. */
        fun create(memberId: Long, tokenHash: String, familyId: UUID, now: Instant): RefreshToken = RefreshToken(
            id = null,
            memberId = memberId,
            tokenHash = tokenHash,
            familyId = familyId,
            expiresAt = now.plus(VALIDITY),
            revokedAt = null,
        )
    }
}
