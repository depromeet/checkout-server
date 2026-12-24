package com.depromeet.checkout.core.auth

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.member.AuthError
import com.depromeet.checkout.core.member.MemberRepository
import com.depromeet.checkout.core.member.MemberStatus
import org.springframework.stereotype.Service
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.UUID

/** 토큰 발급·재발급·로그아웃, 만료된 리프레시 토큰 정리. 로그인 제공자와 약관은 모른다. */
@Service
class TokenService(
    private val memberRepository: MemberRepository,
    private val refreshTokenRepository: RefreshTokenRepository,
    private val accessTokenIssuer: AccessTokenIssuer,
    private val settings: AuthSettings,
    private val clock: Clock,
) {
    /** 로그인한 회원에게 토큰 쌍을 발급한다. 로그인할 때마다 새 토큰 묶음([RefreshToken.familyId])을 시작한다. */
    fun issue(memberId: Long): IssuedTokens = issueTokens(memberId, UUID.randomUUID(), clock.instant())

    /**
     * 리프레시 토큰으로 새 토큰 쌍을 발급하고 쓴 토큰은 폐기한다(로테이션, revoked_at 기록). 새 토큰은 쓴 토큰의 묶음([RefreshToken.familyId])을 물려받는다.
     * 로테이션으로 폐기된 토큰이 다시 오면, 폐기된 지 유예 시간([AuthSettings.refreshTokenReuseGrace]) 안이면
     * 동시 재발급으로 보고 새 토큰 쌍을 주고, 지났으면 탈취로 보고 그 토큰의 로그인 묶음([RefreshToken.familyId]) 토큰을 모두 지운 뒤 거절한다.
     * 다른 로그인 묶음(다른 기기)은 그대로 둔다.
     * 로그아웃·탈취 감지로 지워진 토큰은 모르는 토큰과 같게 거절한다. 탈퇴한 회원이면 그 회원의 토큰을 모두 지우고 거절한다.
     *
     * 트랜잭션을 걸지 않는다. 탈취 감지의 일괄 삭제는 거절 예외와 함께 롤백되면 안 되므로 저장소 메서드가 각각 커밋한다.
     * 폐기 뒤 새 토큰 저장이 실패하면 사용자는 다시 로그인한다.
     */
    fun reissue(refreshToken: String): IssuedTokens {
        val now = clock.instant()
        val stored = refreshTokenRepository.findByTokenHash(hash(refreshToken)) ?: throw unknownRefreshToken()
        rejectIfWithdrawn(stored.memberId)
        if (stored.revokedAt != null) return reissueRotated(stored, now)
        rejectIfExpired(stored, now)
        // 같은 토큰으로 동시에 재발급하면 조건부 폐기가 하나만 통과시킨다. 진 쪽은 다시 읽어 로테이션된 토큰의 규칙을 적용한다.
        if (!refreshTokenRepository.revoke(stored.id!!, now)) {
            val current = refreshTokenRepository.findByTokenHash(stored.tokenHash) ?: throw unknownRefreshToken()
            return reissueRotated(current, now)
        }
        return issueTokens(stored.memberId, stored.familyId, now)
    }

    /** 리프레시 토큰 행을 지운다. 모르는 토큰이어도 실패하지 않는다. 다른 기기의 토큰은 그대로 둔다. */
    fun logout(refreshToken: String) {
        val stored = refreshTokenRepository.findByTokenHash(hash(refreshToken)) ?: return
        refreshTokenRepository.delete(stored.id!!)
    }

    /** 회원의 리프레시 토큰을 모두 지워 모든 기기에서 로그아웃시키고, 지운 수를 돌려준다. */
    fun logoutAll(memberId: Long): Int = refreshTokenRepository.deleteAllByMemberId(memberId)

    /** 만료된 리프레시 토큰 행을 지우고 지운 수를 돌려준다. 예약 작업이 하루 한 번 부른다. */
    fun deleteExpiredRefreshTokens(): Int = refreshTokenRepository.deleteExpired(clock.instant())

    /** 로테이션으로 이미 폐기된 토큰이 다시 왔다. */
    private fun reissueRotated(stored: RefreshToken, now: Instant): IssuedTokens {
        val revokedAt = checkNotNull(stored.revokedAt)
        if (now.isAfter(revokedAt.plus(settings.refreshTokenReuseGrace))) {
            val deleted = refreshTokenRepository.deleteAllByFamilyId(stored.familyId)
            // 폐기 뒤 지난 시간을 남겨 동시 재발급이 유예를 조금 넘긴 것인지, 오래된 토큰이 다시 온 것인지 가른다.
            val sinceRevoked = Duration.between(revokedAt, now)
            throw AppException(
                AuthError.AUTH_INVALID_REFRESH_TOKEN,
                "재발급으로 폐기한 리프레시 토큰이 다시 와 탈취로 보고 같은 묶음을 지웠다: " +
                    "refreshTokenId=${stored.id}, memberId=${stored.memberId}, " +
                    "sinceRevokedSeconds=${sinceRevoked.seconds}, " +
                    "graceSeconds=${settings.refreshTokenReuseGrace.seconds}, count=$deleted",
            )
        }
        rejectIfExpired(stored, now)
        return issueTokens(stored.memberId, stored.familyId, now)
    }

    /** 탈퇴 처리에서 토큰을 지우지 못했더라도 탈퇴한 회원에게 토큰을 주지 않는다. */
    private fun rejectIfWithdrawn(memberId: Long) {
        if (memberRepository.findById(memberId)?.status == MemberStatus.ACTIVE) return
        val deleted = refreshTokenRepository.deleteAllByMemberId(memberId)
        throw AppException(
            AuthError.AUTH_INVALID_REFRESH_TOKEN,
            "탈퇴했거나 없는 회원의 리프레시 토큰이라 모두 지웠다: memberId=$memberId, count=$deleted",
        )
    }

    private fun rejectIfExpired(stored: RefreshToken, now: Instant) {
        if (!now.isBefore(stored.expiresAt)) {
            throw AppException(AuthError.AUTH_INVALID_REFRESH_TOKEN, "만료된 리프레시 토큰이다: refreshTokenId=${stored.id}")
        }
    }

    private fun unknownRefreshToken() =
        AppException(AuthError.AUTH_INVALID_REFRESH_TOKEN, "모르는 리프레시 토큰이다(발급하지 않았거나 지웠다)")

    private fun issueTokens(memberId: Long, familyId: UUID, now: Instant): IssuedTokens {
        val accessToken = accessTokenIssuer.issue(memberId, now)
        val refreshToken = newRefreshToken()
        val stored = refreshTokenRepository.save(RefreshToken.create(memberId, hash(refreshToken), familyId, now))
        return IssuedTokens(accessToken.value, accessToken.expiresAt, refreshToken, stored.expiresAt)
    }

    /** 추측할 수 없는 무작위 256비트. 서버가 DB 에서 찾아 확인하므로 서명하지 않는다. */
    private fun newRefreshToken(): String {
        val bytes = ByteArray(REFRESH_TOKEN_BYTES).also(secureRandom::nextBytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    /** 무작위 토큰이라 느린 해시(bcrypt 등)가 필요 없다. 같은 원문은 같은 해시가 나와 해시로 찾을 수 있다. */
    private fun hash(refreshToken: String): String =
        MessageDigest.getInstance("SHA-256").digest(refreshToken.toByteArray()).joinToString("") { "%02x".format(it) }

    companion object {
        private const val REFRESH_TOKEN_BYTES = 32
        private val secureRandom = SecureRandom()
    }
}
