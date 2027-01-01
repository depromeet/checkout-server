package com.depromeet.checkout.core.auth

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.member.AuthError
import com.depromeet.checkout.core.member.AuthProvider
import com.depromeet.checkout.core.member.FakeMemberRepository
import com.depromeet.checkout.core.member.MemberAccountService
import com.depromeet.checkout.core.member.MemberStatus
import com.depromeet.checkout.core.metric.BehaviorEventService
import com.depromeet.checkout.core.metric.FakeBehaviorEventRepository
import com.depromeet.checkout.core.metric.FakeWithdrawalReasonRepository
import com.depromeet.checkout.core.metric.WithdrawalReasonService
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import java.security.MessageDigest
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [TokenService] 의 토큰 발급(로그인을 거쳐)·재발급·로그아웃·만료 정리. */
@ExtendWith(OutputCaptureExtension::class)
class AuthTokenTest {
    private val memberRepository = FakeMemberRepository()
    private val refreshTokenRepository = FakeRefreshTokenRepository()
    private val kakao = FakeOAuthClient()

    private fun authServiceAt(now: Instant) = AuthService(
        listOf(kakao),
        memberRepository,
        MemberAccountService(memberRepository),
        tokenServiceAt(now),
        Clock.fixed(now, ZoneOffset.UTC),
        BehaviorEventService(FakeBehaviorEventRepository(), Clock.fixed(now, ZoneOffset.UTC)),
        WithdrawalReasonService(FakeWithdrawalReasonRepository()),
        MemberWithdrawalService(MemberAccountService(memberRepository), refreshTokenRepository),
    )

    private fun tokenServiceAt(now: Instant, reuseGrace: Duration = REUSE_GRACE) = TokenService(
        memberRepository,
        refreshTokenRepository,
        FakeAccessTokenIssuer(),
        AuthSettings(refreshTokenReuseGrace = reuseGrace),
        Clock.fixed(now, ZoneOffset.UTC),
    )

    private val authService = authServiceAt(NOW)
    private val tokenService = tokenServiceAt(NOW)

    @Test
    fun `로그인하면 액세스 토큰과 14일 뒤 만료되는 리프레시 토큰을 준다`() {
        val result = login()

        assertEquals("access:${result.memberId}:${NOW.epochSecond}", result.tokens.accessToken)
        assertEquals(NOW.plus(Duration.ofMinutes(30)), result.tokens.accessTokenExpiresAt)
        assertEquals(NOW.plus(Duration.ofDays(14)), result.tokens.refreshTokenExpiresAt)
    }

    @Test
    fun `리프레시 토큰은 원문 대신 SHA-256 해시로 저장한다`() {
        val result = login()

        val stored = refreshTokenRepository.findAll(result.memberId).single()
        assertEquals(sha256Hex(result.tokens.refreshToken), stored.tokenHash)
        assertNotEquals(result.tokens.refreshToken, stored.tokenHash)
        assertEquals(NOW.plus(Duration.ofDays(14)), stored.expiresAt)
    }

    @Test
    fun `로그인할 때마다 다른 리프레시 토큰을 준다`() {
        val first = login("first")
        val second = login("second")

        assertNotEquals(first.tokens.refreshToken, second.tokens.refreshToken)
    }

    @Test
    fun `로그인할 때마다 새 토큰 묶음을 시작한다`() {
        val first = login("first")
        val second = login("second")

        assertNotEquals(familyIdOf(first.tokens.refreshToken), familyIdOf(second.tokens.refreshToken))
    }

    @Test
    fun `재발급한 토큰은 쓰던 토큰의 묶음을 물려받는다`() {
        val login = login()

        val reissued = tokenService.reissue(login.tokens.refreshToken)
        val reissuedAgain = tokenService.reissue(reissued.refreshToken)

        val familyId = familyIdOf(login.tokens.refreshToken)
        assertEquals(familyId, familyIdOf(reissued.refreshToken))
        assertEquals(familyId, familyIdOf(reissuedAgain.refreshToken))
    }

    @Test
    fun `유예 시간 안에 다시 온 토큰으로 받은 토큰도 같은 묶음이다`() {
        val login = login()
        tokenService.reissue(login.tokens.refreshToken)

        val again = tokenServiceAt(NOW.plus(REUSE_GRACE)).reissue(login.tokens.refreshToken)

        assertEquals(familyIdOf(login.tokens.refreshToken), familyIdOf(again.refreshToken))
    }

    @Test
    fun `리프레시 토큰으로 재발급하면 새 토큰 쌍을 주고 쓴 토큰은 폐기한다`() {
        val login = login()
        val later = NOW.plus(Duration.ofHours(1))

        val reissued = tokenServiceAt(later).reissue(login.tokens.refreshToken)

        assertEquals("access:${login.memberId}:${later.epochSecond}", reissued.accessToken)
        assertEquals(later.plus(Duration.ofDays(14)), reissued.refreshTokenExpiresAt)
        assertNotEquals(login.tokens.refreshToken, reissued.refreshToken)
        assertEquals(later, refreshTokenRepository.findByTokenHash(sha256Hex(login.tokens.refreshToken))?.revokedAt)
        assertActive(reissued.refreshToken)
    }

    @Test
    fun `재발급으로 폐기되고 유예 시간이 지난 토큰이 다시 오면 거절하고 그 로그인 묶음의 토큰만 지운다`() {
        val familyA = login("device-a")
        val familyB = login("device-b")
        val reissuedA = tokenService.reissue(familyA.tokens.refreshToken)
        val afterGrace = tokenServiceAt(NOW.plus(REUSE_GRACE).plusSeconds(1))

        val error = assertFailsWith<AppException> { afterGrace.reissue(familyA.tokens.refreshToken) }

        assertEquals(AuthError.AUTH_INVALID_REFRESH_TOKEN, error.errorCode)
        assertNull(refreshTokenRepository.findByTokenHash(sha256Hex(familyA.tokens.refreshToken)), "폐기된 A 토큰이 남았다")
        assertNull(refreshTokenRepository.findByTokenHash(sha256Hex(reissuedA.refreshToken)), "재발급한 A 토큰이 남았다")
        assertActive(familyB.tokens.refreshToken)
        assertNotNull(afterGrace.reissue(familyB.tokens.refreshToken))
    }

    @Test
    fun `탈취 감지 로그에 폐기된 뒤 지난 시간과 유예 시간을 남긴다`() {
        // 먼저 두 번 로그인해 토큰 번호 · 회원 번호 · 지운 개수가 서로 다르게 한다. 같으면 값을 바꿔 넣어도 통과한다.
        repeat(2) { login("other-$it") }
        val login = login()
        val reused = assertNotNull(refreshTokenRepository.findByTokenHash(sha256Hex(login.tokens.refreshToken)))
        tokenService.reissue(login.tokens.refreshToken)
        val before = refreshTokenRepository.findAll(login.memberId).size
        val later = tokenServiceAt(NOW.plusSeconds(95))

        val error = assertFailsWith<AppException> { later.reissue(login.tokens.refreshToken) }

        assertEquals(AuthError.AUTH_INVALID_REFRESH_TOKEN, error.errorCode)
        val deleted = before - refreshTokenRepository.findAll(login.memberId).size
        assertEquals(3, setOf(reused.id, login.memberId, deleted.toLong()).size, "세 값이 서로 달라야 한다")
        assertEquals(
            "refreshTokenId=${reused.id}, memberId=${login.memberId}, sinceRevokedSeconds=95, " +
                "graceSeconds=${REUSE_GRACE.seconds}, count=$deleted",
            error.detail?.substringAfter(": "),
        )
    }

    @Test
    fun `탈취 감지로 지울 때 다른 회원의 토큰은 건드리지 않는다`() {
        val login = login()
        tokenService.reissue(login.tokens.refreshToken)
        kakao.register("someone", OAuthUser(AuthProvider.KAKAO, "kakao-2", "다른 회원", null))
        val someone = authService.login(AuthProvider.KAKAO, OAuthAuthorization.Web("someone", REDIRECT_URI))

        assertFailsWith<AppException> {
            tokenServiceAt(NOW.plus(REUSE_GRACE).plusSeconds(1)).reissue(login.tokens.refreshToken)
        }

        assertActive(someone.tokens.refreshToken)
    }

    @Test
    fun `탈취 감지로 지워진 토큰이 다시 오면 거절만 하고 그 뒤 로그인한 토큰은 그대로 둔다`() {
        val login = login()
        val reissued = tokenService.reissue(login.tokens.refreshToken)
        val afterGrace = tokenServiceAt(NOW.plus(REUSE_GRACE).plusSeconds(1))
        assertFailsWith<AppException> { afterGrace.reissue(login.tokens.refreshToken) }
        kakao.register("relogin", OAuthUser(AuthProvider.KAKAO, "kakao-1", "나현", null))
        val relogin = authServiceAt(
            NOW.plus(REUSE_GRACE).plusSeconds(1),
        ).login(AuthProvider.KAKAO, OAuthAuthorization.Web("relogin", REDIRECT_URI))

        val error = assertFailsWith<AppException> { afterGrace.reissue(reissued.refreshToken) }

        assertEquals(AuthError.AUTH_INVALID_REFRESH_TOKEN, error.errorCode)
        assertActive(relogin.tokens.refreshToken)
    }

    @Test
    fun `재발급으로 폐기된 지 유예 시간 안에 다시 온 토큰이면 새 토큰 쌍을 주고 다른 토큰은 그대로 둔다`() {
        val login = login()
        val reissued = tokenService.reissue(login.tokens.refreshToken)

        val again = tokenServiceAt(NOW.plus(REUSE_GRACE)).reissue(login.tokens.refreshToken)

        assertNotEquals(reissued.refreshToken, again.refreshToken)
        assertActive(again.refreshToken)
        assertActive(reissued.refreshToken)
    }

    @Test
    fun `유예 시간 안이어도 만료된 토큰은 거절한다`() {
        val login = login()
        val beforeExpiry = NOW.plus(RefreshToken.VALIDITY).minusSeconds(10)
        val reissued = tokenServiceAt(beforeExpiry).reissue(login.tokens.refreshToken)

        val error = assertFailsWith<AppException> {
            tokenServiceAt(beforeExpiry.plusSeconds(20)).reissue(login.tokens.refreshToken)
        }

        assertEquals(AuthError.AUTH_INVALID_REFRESH_TOKEN, error.errorCode)
        assertActive(reissued.refreshToken)
    }

    @Test
    fun `유예 시간은 설정값을 따른다`() {
        val login = login()
        tokenService.reissue(login.tokens.refreshToken)
        val tenSecondsLater = NOW.plusSeconds(10)

        assertFailsWith<AppException> {
            tokenServiceAt(tenSecondsLater, reuseGrace = Duration.ofSeconds(5)).reissue(login.tokens.refreshToken)
        }

        assertTrue(refreshTokenRepository.findAll(login.memberId).isEmpty())
    }

    @Test
    fun `같은 토큰으로 동시에 재발급해 진 쪽도 새 토큰 쌍을 받는다`() {
        val login = login()
        lateinit var winner: IssuedTokens
        refreshTokenRepository.beforeNextRevoke = { winner = tokenService.reissue(login.tokens.refreshToken) }

        val loser = tokenService.reissue(login.tokens.refreshToken)

        assertNotEquals(winner.refreshToken, loser.refreshToken)
        assertActive(winner.refreshToken)
        assertActive(loser.refreshToken)
    }

    @Test
    fun `재발급으로 폐기하기 직전에 토큰이 지워지면 모르는 토큰으로 거절하고 새 토큰을 만들지 않는다`() {
        val login = login()
        refreshTokenRepository.beforeNextRevoke = { tokenService.logout(login.tokens.refreshToken) }

        val error = assertFailsWith<AppException> { tokenService.reissue(login.tokens.refreshToken) }

        assertEquals(AuthError.AUTH_INVALID_REFRESH_TOKEN, error.errorCode)
        assertTrue(refreshTokenRepository.findAll(login.memberId).isEmpty())
    }

    @Test
    fun `유예 시간이 0초면 재발급으로 폐기된 토큰이 바로 다시 와도 탈취로 보고 그 묶음을 지운다`() {
        val login = login()
        tokenService.reissue(login.tokens.refreshToken)
        val rightAfter = tokenServiceAt(NOW.plusMillis(1), reuseGrace = Duration.ZERO)

        val error = assertFailsWith<AppException> { rightAfter.reissue(login.tokens.refreshToken) }

        assertEquals(AuthError.AUTH_INVALID_REFRESH_TOKEN, error.errorCode)
        assertTrue(refreshTokenRepository.findAll(login.memberId).isEmpty())
    }

    @Test
    fun `탈퇴한 회원의 리프레시 토큰은 거절하고 그 회원의 토큰을 모두 지운다`() {
        val login = login()
        login("other-device")
        withdraw(login.memberId)

        val error = assertFailsWith<AppException> { tokenService.reissue(login.tokens.refreshToken) }

        assertEquals(AuthError.AUTH_INVALID_REFRESH_TOKEN, error.errorCode)
        assertTrue(refreshTokenRepository.findAll(login.memberId).isEmpty())
    }

    @Test
    fun `탈퇴한 회원이면 재발급에 쓰인 지 유예 시간 안의 토큰도 거절한다`() {
        val login = login()
        tokenService.reissue(login.tokens.refreshToken)
        withdraw(login.memberId)

        val error = assertFailsWith<AppException> {
            tokenServiceAt(NOW.plusSeconds(5)).reissue(login.tokens.refreshToken)
        }

        assertEquals(AuthError.AUTH_INVALID_REFRESH_TOKEN, error.errorCode)
        assertTrue(refreshTokenRepository.findAll(login.memberId).isEmpty())
    }

    @Test
    fun `만료된 리프레시 토큰은 거절한다`() {
        val login = login()
        val expired = NOW.plus(Duration.ofDays(14))

        val error = assertFailsWith<AppException> { tokenServiceAt(expired).reissue(login.tokens.refreshToken) }

        assertEquals(AuthError.AUTH_INVALID_REFRESH_TOKEN, error.errorCode)
    }

    @Test
    fun `발급하지 않은 리프레시 토큰은 거절한다`() {
        login()

        val error = assertFailsWith<AppException> { tokenService.reissue("not-issued-token") }

        assertEquals(AuthError.AUTH_INVALID_REFRESH_TOKEN, error.errorCode)
    }

    @Test
    fun `로그아웃하면 그 리프레시 토큰을 지운다`() {
        val login = login()

        tokenService.logout(login.tokens.refreshToken)

        assertNull(refreshTokenRepository.findByTokenHash(sha256Hex(login.tokens.refreshToken)))
    }

    @Test
    fun `로그아웃한 토큰이 다시 오면 시간과 무관하게 거절만 하고 다른 기기의 토큰은 그대로 둔다`() {
        val login = login()
        val otherDevice = login("other-device")
        tokenService.logout(login.tokens.refreshToken)

        val right = assertFailsWith<AppException> { tokenService.reissue(login.tokens.refreshToken) }
        val afterGrace = assertFailsWith<AppException> {
            tokenServiceAt(NOW.plus(REUSE_GRACE).plusSeconds(1)).reissue(login.tokens.refreshToken)
        }

        assertEquals(AuthError.AUTH_INVALID_REFRESH_TOKEN, right.errorCode)
        assertEquals(AuthError.AUTH_INVALID_REFRESH_TOKEN, afterGrace.errorCode)
        assertActive(otherDevice.tokens.refreshToken)
    }

    @Test
    fun `로그아웃은 다른 기기의 리프레시 토큰을 지우지 않는다`() {
        val login = login()
        val otherDevice = login("other-device")

        tokenService.logout(login.tokens.refreshToken)

        assertActive(otherDevice.tokens.refreshToken)
    }

    @Test
    fun `로그아웃하면 방금 재발급으로 폐기된 토큰으로도 유예 시간 안에 다시 발급받지 못한다`() {
        val login = login()
        val reissued = tokenService.reissue(login.tokens.refreshToken)

        tokenService.logout(reissued.refreshToken)

        val error = assertFailsWith<AppException> { tokenService.reissue(login.tokens.refreshToken) }
        assertEquals(AuthError.AUTH_INVALID_REFRESH_TOKEN, error.errorCode)
        assertTrue(refreshTokenRepository.findAll(login.memberId).isEmpty(), "로그아웃한 로그인의 토큰이 남았다")
    }

    @Test
    fun `모르는 토큰이나 이미 로그아웃한 토큰으로 로그아웃해도 실패하지 않는다`() {
        val login = login()
        tokenService.logout(login.tokens.refreshToken)

        tokenService.logout(login.tokens.refreshToken)
        tokenService.logout("not-issued-token")
    }

    @Test
    fun `만료되고 7일이 지난 리프레시 토큰만 지우고 그 전인 토큰은 폐기 여부와 상관없이 남긴다`() {
        val expired = login("expired")
        val expiredRevoked = login("expired-revoked")
        tokenService.reissue(expiredRevoked.tokens.refreshToken)
        val later = NOW.plusSeconds(60)
        val kept = authServiceAt(later)
            .login(AuthProvider.KAKAO, OAuthAuthorization.Web(register("kept"), REDIRECT_URI))
        val keptRevoked = authServiceAt(later)
            .login(AuthProvider.KAKAO, OAuthAuthorization.Web(register("kept-revoked"), REDIRECT_URI))
        tokenServiceAt(later).reissue(keptRevoked.tokens.refreshToken)

        val deleted = tokenServiceAt(NOW.plus(RefreshToken.VALIDITY).plus(Duration.ofDays(7)))
            .deleteExpiredRefreshTokens()

        assertEquals(3, deleted)
        assertNull(refreshTokenRepository.findByTokenHash(sha256Hex(expired.tokens.refreshToken)))
        assertNull(refreshTokenRepository.findByTokenHash(sha256Hex(expiredRevoked.tokens.refreshToken)))
        assertActive(kept.tokens.refreshToken)
        assertNotNull(refreshTokenRepository.findByTokenHash(sha256Hex(keptRevoked.tokens.refreshToken))?.revokedAt)
    }

    @Test
    fun `웹 리프레시 토큰으로 공유 시트 세션을 발급하면 새 묶음의 토큰을 주고 웹 토큰은 그대로 둔다`() {
        val web = login()

        val share = tokenService.issueShareSession(web.tokens.refreshToken)

        assertEquals("access:${web.memberId}:${NOW.epochSecond}:share", share.accessToken)
        assertEquals(NOW.plus(RefreshToken.VALIDITY), share.refreshTokenExpiresAt)
        assertNotEquals(familyIdOf(web.tokens.refreshToken), familyIdOf(share.refreshToken))
        assertActive(share.refreshToken)
        assertActive(web.tokens.refreshToken)
    }

    @Test
    fun `웹과 공유 시트는 각자 재발급해도 서로의 토큰을 폐기하지 않는다`() {
        val web = login()
        val share = tokenService.issueShareSession(web.tokens.refreshToken)

        val nextShare = tokenService.reissue(share.refreshToken)
        assertActive(web.tokens.refreshToken)
        val nextWeb = tokenService.reissue(web.tokens.refreshToken)

        assertActive(nextShare.refreshToken)
        assertActive(nextWeb.refreshToken)
    }

    @Test
    fun `공유 시트의 액세스 토큰은 여러 번 재발급해도 공유 시트용이고 웹은 웹용이다`() {
        val web = login()
        val share = tokenService.issueShareSession(web.tokens.refreshToken)

        val second = tokenService.reissue(tokenService.reissue(share.refreshToken).refreshToken)
        val nextWeb = tokenService.reissue(web.tokens.refreshToken)

        assertEquals("access:${web.memberId}:${NOW.epochSecond}:share", second.accessToken)
        assertEquals("access:${web.memberId}:${NOW.epochSecond}", nextWeb.accessToken)
    }

    @Test
    fun `공유 시트의 폐기된 토큰을 유예 시간 안에 다시 재발급해도 공유 시트용이다`() {
        val web = login()
        val share = tokenService.issueShareSession(web.tokens.refreshToken)
        tokenService.reissue(share.refreshToken)

        val again = tokenService.reissue(share.refreshToken)

        assertEquals("access:${web.memberId}:${NOW.epochSecond}:share", again.accessToken)
    }

    @Test
    fun `재발급으로 폐기된 웹 토큰도 유예 시간 안이면 공유 시트 세션을 발급한다`() {
        val web = login()
        val nextWeb = tokenService.reissue(web.tokens.refreshToken)

        val share = tokenServiceAt(NOW.plus(REUSE_GRACE)).issueShareSession(web.tokens.refreshToken)

        assertActive(share.refreshToken)
        assertActive(nextWeb.refreshToken)
    }

    @Test
    fun `폐기된 지 유예 시간이 지난 웹 토큰이면 발급을 거절만 하고 웹 로그인과 공유 시트 세션은 지우지 않는다`() {
        val web = login()
        val share = tokenService.issueShareSession(web.tokens.refreshToken)
        val nextWeb = tokenService.reissue(web.tokens.refreshToken)

        val error = assertFailsWith<AppException> {
            tokenServiceAt(NOW.plus(REUSE_GRACE).plusSeconds(1)).issueShareSession(web.tokens.refreshToken)
        }

        assertEquals(AuthError.AUTH_INVALID_REFRESH_TOKEN, error.errorCode)
        assertActive(nextWeb.refreshToken)
        assertActive(share.refreshToken)
    }

    @Test
    fun `공유 시트 토큰으로는 재발급한 뒤에도 공유 시트 세션을 발급하지 않는다`() {
        val web = login()
        val share = tokenService.issueShareSession(web.tokens.refreshToken)
        val nextShare = tokenService.reissue(share.refreshToken)

        for (token in listOf(share.refreshToken, nextShare.refreshToken)) {
            val error = assertFailsWith<AppException> { tokenService.issueShareSession(token) }
            assertEquals(AuthError.AUTH_INVALID_REFRESH_TOKEN, error.errorCode)
        }
        assertActive(nextShare.refreshToken)
        assertActive(web.tokens.refreshToken)
    }

    @Test
    fun `만료됐거나 로그아웃했거나 모르는 토큰이면 공유 시트 세션을 발급하지 않는다`() {
        val expired = login("expired")
        val loggedOut = login("logged-out")
        tokenService.logout(loggedOut.tokens.refreshToken)
        val atExpiry = tokenServiceAt(NOW.plus(RefreshToken.VALIDITY))

        for (token in listOf(expired.tokens.refreshToken, loggedOut.tokens.refreshToken, "not-issued-token")) {
            val error = assertFailsWith<AppException> { atExpiry.issueShareSession(token) }
            assertEquals(AuthError.AUTH_INVALID_REFRESH_TOKEN, error.errorCode)
        }
    }

    @Test
    fun `탈퇴한 회원의 토큰이면 공유 시트 세션을 발급하지 않고 그 회원의 토큰을 모두 지운다`() {
        val web = login()
        withdraw(web.memberId)

        val error = assertFailsWith<AppException> { tokenService.issueShareSession(web.tokens.refreshToken) }

        assertEquals(AuthError.AUTH_INVALID_REFRESH_TOKEN, error.errorCode)
        assertTrue(refreshTokenRepository.findAll(web.memberId).isEmpty())
    }

    @Test
    fun `같은 웹 로그인으로 다시 발급하면 이전 공유 시트 세션만 지운다`() {
        val web = login()
        val otherDevice = login("other-device")
        val otherShare = tokenService.issueShareSession(otherDevice.tokens.refreshToken)
        val old = tokenService.issueShareSession(web.tokens.refreshToken)
        val oldNext = tokenService.reissue(old.refreshToken)
        val nextWeb = tokenService.reissue(web.tokens.refreshToken)

        val share = tokenService.issueShareSession(nextWeb.refreshToken)

        assertDeleted(old.refreshToken)
        assertDeleted(oldNext.refreshToken)
        assertActive(share.refreshToken)
        assertActive(nextWeb.refreshToken)
        assertActive(otherShare.refreshToken)
    }

    @Test
    fun `웹에서 로그아웃하면 재발급한 공유 시트 세션도 지우고 다른 기기는 그대로 둔다`() {
        val web = login()
        val otherDevice = login("other-device")
        val otherShare = tokenService.issueShareSession(otherDevice.tokens.refreshToken)
        val share = tokenService.reissue(tokenService.issueShareSession(web.tokens.refreshToken).refreshToken)

        tokenService.logout(web.tokens.refreshToken)

        assertDeleted(web.tokens.refreshToken)
        assertDeleted(share.refreshToken)
        assertActive(otherDevice.tokens.refreshToken)
        assertActive(otherShare.refreshToken)
        tokenService.logout(share.refreshToken)
    }

    @Test
    fun `공유 시트 토큰으로 로그아웃하면 공유 시트 세션만 지운다`() {
        val web = login()
        val share = tokenService.issueShareSession(web.tokens.refreshToken)

        tokenService.logout(share.refreshToken)

        assertDeleted(share.refreshToken)
        assertActive(web.tokens.refreshToken)
    }

    @Test
    fun `웹 토큰을 탈취로 보면 공유 시트 세션도 지운다`() {
        val web = login()
        val share = tokenService.issueShareSession(web.tokens.refreshToken)
        val nextWeb = tokenService.reissue(web.tokens.refreshToken)

        assertFailsWith<AppException> {
            tokenServiceAt(NOW.plus(REUSE_GRACE).plusSeconds(1)).reissue(web.tokens.refreshToken)
        }

        assertDeleted(nextWeb.refreshToken)
        assertDeleted(share.refreshToken)
    }

    @Test
    fun `공유 시트 토큰을 탈취로 보면 공유 시트 세션만 지우고 웹 로그인으로 다시 발급할 수 있다`() {
        val web = login()
        val share = tokenService.issueShareSession(web.tokens.refreshToken)
        val nextShare = tokenService.reissue(share.refreshToken)
        val afterGrace = tokenServiceAt(NOW.plus(REUSE_GRACE).plusSeconds(1))

        assertFailsWith<AppException> { afterGrace.reissue(share.refreshToken) }

        assertDeleted(nextShare.refreshToken)
        assertActive(web.tokens.refreshToken)
        assertActive(afterGrace.issueShareSession(web.tokens.refreshToken).refreshToken)
    }

    @Test
    fun `웹 로그인이 만료돼 지워진 뒤에도 공유 시트 세션은 재발급할 수 있다`() {
        val web = login()
        val share = tokenService.issueShareSession(web.tokens.refreshToken)
        val nextShare = tokenServiceAt(NOW.plus(Duration.ofDays(10))).reissue(share.refreshToken)
        val afterWebExpiry = tokenServiceAt(NOW.plus(RefreshToken.VALIDITY).plus(TokenService.EXPIRED_RETENTION))

        afterWebExpiry.deleteExpiredRefreshTokens()

        assertDeleted(web.tokens.refreshToken)
        assertActive(afterWebExpiry.reissue(nextShare.refreshToken).refreshToken)
    }

    @Test
    fun `공유 시트 세션을 지운 이유를 로그로 남기고 처음 발급은 남기지 않는다`(output: CapturedOutput) {
        val web = login()
        tokenService.issueShareSession(web.tokens.refreshToken)
        assertFalse("공유 시트 세션을" in output.out, "지운 것이 없는데 로그를 남겼다")

        tokenService.issueShareSession(web.tokens.refreshToken)
        tokenService.logout(web.tokens.refreshToken)

        assertTrue("공유 시트 세션을 다시 발급해 이전 세션을 지웠다: memberId=${web.memberId}, count=1" in output.out)
        assertTrue("로그아웃으로 로그인 묶음을 지웠다: memberId=${web.memberId}, count=2" in output.out)
    }

    private fun assertDeleted(refreshToken: String) {
        assertNull(refreshTokenRepository.findByTokenHash(sha256Hex(refreshToken)), "토큰 행이 남았다")
    }

    private fun login(code: String = "code"): LoginResult =
        authService.login(AuthProvider.KAKAO, OAuthAuthorization.Web(register(code), REDIRECT_URI))

    private fun register(code: String): String {
        kakao.register(code, OAuthUser(AuthProvider.KAKAO, "kakao-1", "나현", null))
        return code
    }

    private fun withdraw(memberId: Long) {
        val member = memberRepository.findById(memberId)!!
        memberRepository.save(member.copy(status = MemberStatus.WITHDRAWN, withdrawnAt = NOW, updatedAt = NOW))
    }

    /** 토큰 행이 남아 있고 폐기되지 않았다. */
    private fun assertActive(refreshToken: String) {
        val stored = assertNotNull(refreshTokenRepository.findByTokenHash(sha256Hex(refreshToken)), "토큰 행이 없다")
        assertNull(stored.revokedAt, "토큰이 폐기됐다")
    }

    private fun familyIdOf(refreshToken: String): UUID =
        assertNotNull(refreshTokenRepository.findByTokenHash(sha256Hex(refreshToken)), "토큰 행이 없다").familyId

    private fun sha256Hex(value: String): String =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }

    companion object {
        private val NOW = Instant.parse("2026-11-21T03:00:00Z")
        private val REUSE_GRACE = Duration.ofSeconds(30)
        private const val REDIRECT_URI = "https://web.example.com/auth/kakao/callback"
    }
}
