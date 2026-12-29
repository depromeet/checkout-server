package com.depromeet.checkout.core.auth

import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * 저장된 리프레시 토큰. [tokenHash] 는 원문의 SHA-256 해시(16진수 64자)다. 원문은 발급할 때 한 번만 내보내고 저장하지 않는다.
 * [familyId] 는 한 번의 로그인에서 시작된 토큰 묶음이다. 재발급한 토큰은 쓰던 토큰의 값을 물려받는다.
 * [webFamilyId] 는 앱 공유 시트의 토큰이 어느 웹 로그인([familyId])에서 나왔는지다. 웹 토큰은 null 이다. 재발급한 토큰도 물려받는다.
 * 공유 시트의 문제로 웹까지 로그아웃되지 않게 묶음을 나누고, 웹에서 로그아웃하면 공유 시트도 지울 수 있게 이 값으로 잇는다.
 */
data class RefreshToken(
    val id: Long?,
    val memberId: Long,
    val tokenHash: String,
    val familyId: UUID,
    /** 만료될 시각. */
    val expiresAt: Instant,
    val revokedAt: Instant?,
    val webFamilyId: UUID? = null,
) {
    /** 앱 공유 시트가 쓰는 토큰인지. */
    val isShareSession: Boolean get() = webFamilyId != null

    /** 발급한 시각. 유효 기간이 늘 [VALIDITY] 라 만료 시각에서 거꾸로 구한다. [VALIDITY] 를 바꾸면 전에 발급한 토큰의 값이 어긋난다. */
    val issuedAt: Instant get() = expiresAt.minus(VALIDITY)

    /** 이 토큰이 나온 로그인. 공유 시트 토큰이면 웹 로그인의 묶음이다. */
    val loginFamilyId: UUID get() = webFamilyId ?: familyId

    init {
        require(tokenHash.length == HASH_LENGTH) { "토큰 해시는 ${HASH_LENGTH}자다" }
    }

    companion object {
        const val HASH_LENGTH = 64
        val VALIDITY: Duration = Duration.ofDays(14)

        /** 지금 발급한 토큰. 발급 뒤 [VALIDITY] 가 지나면 만료된다. */
        fun create(
            memberId: Long,
            tokenHash: String,
            familyId: UUID,
            now: Instant,
            webFamilyId: UUID? = null,
        ): RefreshToken = RefreshToken(
            id = null,
            memberId = memberId,
            tokenHash = tokenHash,
            familyId = familyId,
            expiresAt = now.plus(VALIDITY),
            revokedAt = null,
            webFamilyId = webFamilyId,
        )
    }
}
