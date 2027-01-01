package com.depromeet.checkout.core.auth

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.member.AuthError
import com.depromeet.checkout.core.member.MemberRepository
import com.depromeet.checkout.core.member.MemberStatus
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.UUID

/** 토큰 발급(앱 공유 시트용 포함)·재발급·로그아웃, 만료된 리프레시 토큰 정리. 로그인 제공자와 약관은 모른다. */
@Service
class TokenService(
    private val memberRepository: MemberRepository,
    private val refreshTokenRepository: RefreshTokenRepository,
    private val accessTokenIssuer: AccessTokenIssuer,
    private val settings: AuthSettings,
    private val clock: Clock,
) {
    /** 로그인한 회원에게 토큰 쌍을 발급한다. 로그인할 때마다 새 토큰 묶음([RefreshToken.familyId])을 시작한다. */
    fun issue(memberId: Long): IssuedTokens {
        val now = clock.instant()
        return issueTokens(memberId, now) { hash ->
            refreshTokenRepository.save(RefreshToken.create(memberId, hash, UUID.randomUUID(), now))
        }
    }

    /**
     * 리프레시 토큰으로 새 토큰 쌍을 발급하고 쓴 토큰은 폐기한다(로테이션, revoked_at 기록). 새 토큰은 쓴 토큰의 묶음([RefreshToken.familyId])을 물려받는다.
     * 로테이션으로 폐기된 토큰이 다시 오면, 폐기된 지 유예 시간([AuthSettings.refreshTokenReuseGrace]) 안이면
     * 동시 재발급으로 보고 새 토큰 쌍을 주고, 지났으면 탈취로 보고 그 로그인([RefreshTokenRepository.deleteLogin])을 지운 뒤 거절한다.
     * 다른 로그인 묶음(다른 기기)은 그대로 둔다. 공유 시트 토큰이면 공유 시트 세션만 지우고 웹 로그인은 둔다.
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
        return rotate(stored, now)
    }

    /**
     * 웹의 리프레시 토큰으로 앱 공유 시트가 쓸 토큰 쌍을 발급한다. 공유 시트는 웹뷰 밖에서 서버를 불러 웹 로그인을 쓸 수 없다.
     * 웹 토큰은 웹이 계속 쓰므로 폐기하지 않는다. 같은 웹 로그인으로 전에 발급한 공유 시트 세션은 지운다. 앱은 하나만 쓴다.
     *
     * 재발급으로 폐기된 토큰도 유예 시간 안이면 받는다. 로그인 직후 웹이 바로 재발급해, 앱이 읽은 토큰이 이미 폐기됐을 수 있다.
     * 유예 시간이 지났으면 거절만 한다. 앱이 오래된 토큰을 읽은 것일 수 있어, [reissue] 와 달리 웹 로그인을 지우지 않는다.
     * 공유 시트 토큰으로는 발급하지 않는다. 새어 나간 공유 시트 토큰으로 세션을 더 만들지 못하게 한다.
     *
     * 웹 로그아웃이 토큰 확인과 저장 사이에 끝나면 공유 시트 세션이 남을 수 있다. 잠그지 않고, 앱이 늦게 온 응답을 버린다.
     * 발급끼리 겹치면 공유 시트 세션이 둘 남을 수 있다. 다음 발급이나 웹 로그아웃 때 함께 지워진다.
     */
    fun issueShareSession(webRefreshToken: String): IssuedTokens {
        val now = clock.instant()
        val web = refreshTokenRepository.findByTokenHash(hash(webRefreshToken)) ?: throw unknownRefreshToken()
        rejectIfWithdrawn(web.memberId)
        if (web.isShareSession) {
            throw AppException(
                AuthError.AUTH_INVALID_REFRESH_TOKEN,
                "공유 시트 토큰으로 공유 시트 세션을 발급하려 했다: refreshTokenId=${web.id}, memberId=${web.memberId}",
            )
        }
        if (web.revokedAt != null && isGraceOver(web.revokedAt, now)) {
            throw AppException(
                AuthError.AUTH_INVALID_REFRESH_TOKEN,
                "재발급으로 폐기한 리프레시 토큰으로 공유 시트 세션을 발급하려 했다: ${reuseDetail(web, web.revokedAt, now)}",
            )
        }
        rejectIfExpired(web, now)
        return issueTokens(web.memberId, now) { hash ->
            val token = RefreshToken.create(web.memberId, hash, UUID.randomUUID(), now, webFamilyId = web.familyId)
            val replaced = refreshTokenRepository.replaceShareSession(token)
            if (replaced > 0) {
                log.info("공유 시트 세션을 다시 발급해 이전 세션을 지웠다: memberId={}, count={}", web.memberId, replaced)
            }
            token
        }
    }

    /**
     * 그 토큰의 로그인을 지운다([RefreshTokenRepository.deleteLogin]). 모르는 토큰이어도 실패하지 않는다. 다른 기기의 토큰은 그대로 둔다.
     * 보낸 토큰 하나만 지우면, 방금 재발급으로 폐기된 토큰으로 유예 시간 안에 다시 발급받을 수 있다.
     */
    fun logout(refreshToken: String) {
        val stored = refreshTokenRepository.findByTokenHash(hash(refreshToken)) ?: return
        val deleted = refreshTokenRepository.deleteLogin(stored.familyId)
        log.info("로그아웃으로 로그인 묶음을 지웠다: memberId={}, count={}", stored.memberId, deleted)
    }

    /** 회원의 리프레시 토큰을 모두 지워 모든 기기에서 로그아웃시키고, 지운 수를 돌려준다. */
    fun logoutAll(memberId: Long): Int = refreshTokenRepository.deleteAllByMemberId(memberId)

    /** 회원의 로그인 중 [time] 전에 시작한 것만 지우고 지운 토큰 수를 돌려준다. 그 뒤에 새로 한 로그인은 남긴다. */
    fun logoutStartedBefore(memberId: Long, time: Instant): Int =
        refreshTokenRepository.deleteLoginsStartedBefore(memberId, time)

    /**
     * 만료되고 [EXPIRED_RETENTION] 이 지난 리프레시 토큰 행을 지우고 지운 수를 돌려준다. 예약 작업이 하루 한 번 부른다.
     * 바로 지우면 애플 연결 끊김 알림이 늦게 왔을 때, 끊은 뒤 재발급한 토큰만 남아 새 로그인으로 잘못 본다([logoutStartedBefore]).
     */
    fun deleteExpiredRefreshTokens(): Int =
        refreshTokenRepository.deleteExpired(clock.instant().minus(EXPIRED_RETENTION))

    /** 로테이션으로 이미 폐기된 토큰이 다시 왔다. */
    private fun reissueRotated(stored: RefreshToken, now: Instant): IssuedTokens {
        val revokedAt = checkNotNull(stored.revokedAt)
        if (isGraceOver(revokedAt, now)) {
            val deleted = refreshTokenRepository.deleteLogin(stored.familyId)
            throw AppException(
                AuthError.AUTH_INVALID_REFRESH_TOKEN,
                "재발급으로 폐기한 리프레시 토큰이 다시 와 탈취로 보고 같은 묶음을 지웠다: " +
                    "${reuseDetail(stored, revokedAt, now)}, count=$deleted",
            )
        }
        rejectIfExpired(stored, now)
        return rotate(stored, now)
    }

    private fun isGraceOver(revokedAt: Instant, now: Instant): Boolean =
        now.isAfter(revokedAt.plus(settings.refreshTokenReuseGrace))

    /** 폐기 뒤 지난 시간을 남겨 동시 재발급이 유예를 조금 넘긴 것인지, 오래된 토큰이 다시 온 것인지 가른다. */
    private fun reuseDetail(stored: RefreshToken, revokedAt: Instant, now: Instant): String =
        "refreshTokenId=${stored.id}, memberId=${stored.memberId}, " +
            "sinceRevokedSeconds=${Duration.between(revokedAt, now).seconds}, " +
            "graceSeconds=${settings.refreshTokenReuseGrace.seconds}"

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

    /** 쓰던 토큰과 같은 묶음의 새 토큰 쌍. 공유 시트 토큰이면 어느 웹 로그인에서 나왔는지도 물려받는다. */
    private fun rotate(used: RefreshToken, now: Instant): IssuedTokens = issueTokens(used.memberId, now) { hash ->
        refreshTokenRepository.save(
            RefreshToken.create(used.memberId, hash, used.familyId, now, webFamilyId = used.webFamilyId),
        )
    }

    /**
     * [store] 는 새 리프레시 토큰의 해시를 받아 저장하고, 저장한 토큰을 돌려준다.
     * 공유 시트용인지는 저장한 토큰으로 정한다. 첫 발급과 재발급이 같은 기준을 써, 재발급한 액세스 토큰에도 표시가 남는다.
     */
    private fun issueTokens(memberId: Long, now: Instant, store: (hash: String) -> RefreshToken): IssuedTokens {
        val refreshToken = newRefreshToken()
        val stored = store(hash(refreshToken))
        val accessToken = accessTokenIssuer.issue(memberId, now, stored.isShareSession)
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
        /** 만료된 토큰 행을 더 두는 기간. 애플 알림이 이만큼 늦어도 끊기 전에 시작한 로그인을 가린다. */
        val EXPIRED_RETENTION: Duration = Duration.ofDays(7)

        private const val REFRESH_TOKEN_BYTES = 32
        private val secureRandom = SecureRandom()
        private val log = LoggerFactory.getLogger(TokenService::class.java)
    }
}
