package com.depromeet.checkout.core.auth

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.member.AuthError
import com.depromeet.checkout.core.member.AuthProvider
import com.depromeet.checkout.core.member.FakeMemberRepository
import com.depromeet.checkout.core.member.Member
import com.depromeet.checkout.core.member.MemberAccountService
import com.depromeet.checkout.core.member.MemberRepository
import com.depromeet.checkout.core.member.MemberStatus
import com.depromeet.checkout.core.member.OAuthToken
import com.depromeet.checkout.core.member.SignUpResult
import com.depromeet.checkout.core.member.memberTermsService
import com.depromeet.checkout.core.member.signedUpMember
import com.depromeet.checkout.core.metric.BehaviorEvent
import com.depromeet.checkout.core.metric.BehaviorEventName
import com.depromeet.checkout.core.metric.FakeBehaviorEventRepository
import com.depromeet.checkout.core.metric.FakeWithdrawalReasonRepository
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [AuthService] 의 애플 로그인 · 탈퇴 · 애플 서버 알림. */
@ExtendWith(OutputCaptureExtension::class)
class AppleLoginTest {
    private val memberRepository = FakeMemberRepository()
    private val refreshTokenRepository = FakeRefreshTokenRepository()
    private val apple = FakeAppleLoginClient()
    private val events = FakeBehaviorEventRepository()
    private val withdrawalReasons = FakeWithdrawalReasonRepository()
    private val authService = authServiceWith(memberRepository)

    @Test
    fun `처음 보는 애플 계정이면 웹이 넘긴 이름으로 가입하고 애플 토큰을 저장한다`() {
        apple.register("code", "apple-1", TOKEN, "relay@privaterelay.appleid.com")

        val result = authService.login(AuthProvider.APPLE, web("code", name = "홍길동"))

        assertTrue(result.newMember)
        assertTrue(result.termsAgreementRequired)
        val member = memberRepository.findById(result.memberId)!!
        assertEquals("홍길동", member.nickname)
        assertEquals("relay@privaterelay.appleid.com", member.email)
        assertEquals(TOKEN, memberRepository.findActiveCredential(AuthProvider.APPLE, "apple-1")?.oauthToken)
        assertEquals(1, refreshTokenRepository.findAll(result.memberId).size)
    }

    @Test
    fun `애플이 이름과 이메일을 주지 않으면 기본 닉네임으로 가입한다`() {
        apple.register("code", "apple-1", TOKEN)

        val result = authService.login(AuthProvider.APPLE, web("code", name = null))

        val member = memberRepository.findById(result.memberId)!!
        assertEquals(MemberAccountService.DEFAULT_NICKNAME, member.nickname)
        assertNull(member.email)
    }

    @Test
    fun `다시 로그인하면 같은 회원이고 애플 토큰을 새것으로 덮어쓴다`() {
        apple.register("first", "apple-1", TOKEN)
        apple.register("second", "apple-1", NEW_TOKEN)
        val first = authService.login(AuthProvider.APPLE, web("first"))

        val second = authService.login(AuthProvider.APPLE, web("second"))

        assertFalse(second.newMember)
        assertEquals(first.memberId, second.memberId)
        assertEquals(NEW_TOKEN, memberRepository.findCredentials(first.memberId).single().oauthToken)
    }

    @Test
    fun `애플 토큰을 저장하지 못하면 로그인도 실패하고 우리 토큰을 주지 않는다`() {
        apple.register("code", "apple-1", TOKEN)
        val members = object : MemberRepository by memberRepository {
            override fun saveOAuthToken(memberId: Long, provider: AuthProvider, token: OAuthToken) = false
        }

        val error = assertFailsWith<AppException> { authServiceWith(members).login(AuthProvider.APPLE, web("code")) }

        assertEquals(AuthError.AUTH_UNAUTHORIZED, error.errorCode)
        val memberId = memberRepository.findActiveCredential(AuthProvider.APPLE, "apple-1")!!.memberId
        assertEquals(emptyList(), refreshTokenRepository.findAll(memberId))
    }

    @Test
    fun `로그인하는 사이 탈퇴하고 다시 가입했으면 새 회원의 애플 토큰을 덮어쓰지 않고 실패한다`() {
        signedUp()
        apple.register("again", "apple-signup", NEW_TOKEN)
        var newMemberId: Long? = null
        val members = object : MemberRepository by memberRepository {
            override fun findById(id: Long): Member? {
                val found = memberRepository.findById(id)
                authService.withdraw(id, setOf(WithdrawalReason.OTHER))
                newMemberId = authService.login(AuthProvider.APPLE, web("again")).memberId
                return found
            }
        }

        val error = assertFailsWith<AppException> { authServiceWith(members).login(AuthProvider.APPLE, web("signup")) }

        assertEquals(AuthError.AUTH_UNAUTHORIZED, error.errorCode)
        assertEquals(NEW_TOKEN, memberRepository.findCredentials(newMemberId!!).single().oauthToken)
    }

    @Test
    fun `가입하는 사이 같은 애플 계정이 먼저 가입하면 그 회원으로 로그인한다`() {
        apple.register("code", "apple-1", TOKEN)
        var other: Member? = null
        val members = object : MemberRepository by memberRepository {
            override fun signUp(member: Member, provider: AuthProvider, providerUserId: String): SignUpResult {
                other = memberRepository.signUp(member, provider, providerUserId).signedUpMember()
                return memberRepository.signUp(member, provider, providerUserId)
            }
        }

        val result = authServiceWith(members).login(AuthProvider.APPLE, web("code"))

        assertEquals(other?.id, result.memberId)
        assertFalse(result.newMember)
        assertEquals(TOKEN, memberRepository.findCredentials(result.memberId).single().oauthToken)
    }

    @Test
    fun `내 정보의 로그인 방식은 APPLE 이다`() {
        val memberId = signedUp()

        assertEquals(
            AuthProvider.APPLE,
            memberTermsService(memberRepository).myInfo(memberId).loginProvider,
        )
    }

    @Test
    fun `탈퇴하면 저장한 토큰으로 애플 연결을 끊고 토큰을 지운다`() {
        val memberId = signedUp()

        authService.withdraw(memberId, setOf(WithdrawalReason.OTHER))

        assertEquals(listOf<OAuthToken?>(TOKEN), apple.unlinked.map { it.oauthToken })
        val credential = memberRepository.findCredentials(memberId).single()
        assertEquals(NOW, credential.revokedAt)
        assertNull(credential.oauthToken)
    }

    @Test
    fun `애플 연결 끊기가 실패해도 탈퇴하고, 나중에 끊을 수 있게 애플 토큰을 남긴다`(output: CapturedOutput) {
        val memberId = signedUp()
        apple.unlinkFails = true

        authService.withdraw(memberId, setOf(WithdrawalReason.OTHER))

        assertEquals(MemberStatus.WITHDRAWN, memberRepository.findById(memberId)!!.status)
        val credential = memberRepository.findCredentials(memberId).single()
        assertEquals(NOW, credential.revokedAt)
        assertEquals(TOKEN, credential.oauthToken)
        assertEquals(emptyList(), refreshTokenRepository.findAll(memberId))
        // 외부 API 실패 대시보드가 찾는 문구다.
        val log = "[AUTH_OAUTH_UNAVAILABLE] 애플 연결을 끊지 못했지만 탈퇴는 계속한다: memberId=$memberId, detail="
        assertTrue(output.all.lines().any { "ERROR" in it && log in it }, output.all)
    }

    @Test
    fun `탈퇴한 뒤 같은 애플 계정으로 로그인하면 새 회원으로 가입한다`() {
        val oldMemberId = signedUp()
        authService.withdraw(oldMemberId, setOf(WithdrawalReason.OTHER))

        val result = authService.login(AuthProvider.APPLE, web("signup"))

        assertTrue(result.newMember)
        assertNotEquals(oldMemberId, result.memberId)
    }

    @Test
    fun `애플에서 연결만 끊었다는 알림이면 모든 기기에서 로그아웃하고 탈퇴시키지 않는다`() {
        val memberId = signedUp()
        authService.login(AuthProvider.APPLE, web("signup"))

        notify(AppleNotificationType.CONSENT_REVOKED)

        assertEquals(emptyList(), refreshTokenRepository.findAll(memberId))
        assertEquals(MemberStatus.ACTIVE, memberRepository.findById(memberId)!!.status)
    }

    @Test
    fun `연결을 끊은 뒤 새로 한 로그인은 알림이 늦게 오거나 다시 와도 남긴다`() {
        val memberId = signedUp()
        loginAt(NOW.plusSeconds(60))

        repeat(2) { notify(AppleNotificationType.CONSENT_REVOKED, occurredAt = NOW.plusSeconds(30)) }

        assertEquals(listOf(NOW.plusSeconds(60)), refreshTokenRepository.findAll(memberId).map { it.issuedAt })
    }

    @Test
    fun `연결을 끊기 전에 한 로그인은 그 뒤에 재발급했어도 지운다`() {
        apple.register("signup", "apple-signup", TOKEN)
        val login = authService.login(AuthProvider.APPLE, web("signup"))
        tokenServiceAt(NOW.plusSeconds(60)).reissue(login.tokens.refreshToken)

        notify(AppleNotificationType.CONSENT_REVOKED, occurredAt = NOW.plusSeconds(30))

        assertEquals(emptyList(), refreshTokenRepository.findAll(login.memberId))
    }

    @Test
    fun `끊기 전에 받은 토큰이 만료된 뒤에 알림이 와도 끊기 전에 한 로그인을 지운다`() {
        apple.register("signup", "apple-signup", TOKEN)
        val login = authService.login(AuthProvider.APPLE, web("signup"))
        val revokedAt = NOW.plus(Duration.ofDays(13))
        tokenServiceAt(revokedAt.plusSeconds(60)).reissue(login.tokens.refreshToken)
        tokenServiceAt(NOW.plus(RefreshToken.VALIDITY)).deleteExpiredRefreshTokens()

        notify(AppleNotificationType.CONSENT_REVOKED, occurredAt = revokedAt)

        assertEquals(emptyList(), refreshTokenRepository.findAll(login.memberId))
    }

    @Test
    fun `애플 계정을 지웠다는 알림이면 탈퇴시키고 모든 기기에서 로그아웃하고 애플 토큰을 지운다`() {
        val memberId = signedUp()
        authService.login(AuthProvider.APPLE, web("signup"))

        notify(AppleNotificationType.ACCOUNT_DELETED)

        val member = memberRepository.findById(memberId)!!
        assertEquals(MemberStatus.WITHDRAWN, member.status)
        assertEquals(NOW, member.withdrawnAt)
        assertEquals(emptyList(), refreshTokenRepository.findAll(memberId))
        val credential = memberRepository.findCredentials(memberId).single()
        assertEquals(NOW, credential.revokedAt)
        assertNull(credential.oauthToken)
        // 애플 계정이 없어져 끊을 연결이 없다.
        assertEquals(emptyList(), apple.unlinked)
    }

    @Test
    fun `애플 계정을 지워 탈퇴하면 탈퇴 이벤트만 남기고 사유는 남기지 않는다`() {
        val memberId = signedUp()

        notify(AppleNotificationType.ACCOUNT_DELETED)

        assertEquals(
            listOf(BehaviorEvent(BehaviorEventName.MEMBER_WITHDRAWN, memberId, emptyMap(), NOW)),
            events.all(),
        )
        assertEquals(emptyList(), withdrawalReasons.all())
    }

    @Test
    fun `애플 계정 삭제 알림이 여러 번 와도 탈퇴 이벤트는 한 번만 남긴다`() {
        signedUp()

        notify(AppleNotificationType.ACCOUNT_DELETED)
        notify(AppleNotificationType.ACCOUNT_DELETED)

        assertEquals(1, events.all().size)
    }

    @Test
    fun `애플 계정 삭제 알림을 처리하는 사이 회원이 먼저 탈퇴했으면 이벤트를 또 남기지 않는다`() {
        val memberId = signedUp()
        val members = object : MemberRepository by memberRepository {
            override fun findById(id: Long): Member? {
                val found = memberRepository.findById(id)
                authService.withdraw(id, setOf(WithdrawalReason.OTHER))
                return found
            }
        }
        apple.registerNotification("payload", AppleNotification(AppleNotificationType.ACCOUNT_DELETED, "apple-signup"))

        authServiceWith(members).receiveAppleNotification("payload")

        assertEquals(MemberStatus.WITHDRAWN, memberRepository.findById(memberId)!!.status)
        assertEquals(1, events.all().size)
    }

    @Test
    fun `이메일 전달 변경과 모르는 종류의 알림은 로그인에 영향을 주지 않는다`() {
        val memberId = signedUp()
        for (type in listOf(AppleNotificationType.EMAIL_CHANGED, AppleNotificationType.UNKNOWN)) {
            apple.registerNotification("payload", AppleNotification(type, "apple-signup"))

            authService.receiveAppleNotification("payload")

            assertEquals(1, refreshTokenRepository.findAll(memberId).size, "$type")
        }
    }

    @Test
    fun `모르는 사용자나 탈퇴한 회원의 알림은 무시하고 다른 회원을 로그아웃시키지 않는다`() {
        val withdrawnId = signedUp()
        authService.withdraw(withdrawnId, setOf(WithdrawalReason.OTHER))
        apple.register("other", "apple-other", TOKEN)
        val otherId = authService.login(AuthProvider.APPLE, web("other")).memberId
        for (user in listOf("apple-signup", "apple-unknown")) {
            apple.registerNotification("payload", AppleNotification(AppleNotificationType.CONSENT_REVOKED, user))

            authService.receiveAppleNotification("payload")

            assertEquals(1, refreshTokenRepository.findAll(otherId).size, user)
        }
    }

    private fun loginAt(time: Instant) = authService(
        listOf(FakeOAuthClient(), apple),
        memberRepository,
        refreshTokenRepository,
        clockAt(time),
        events,
        withdrawalReasons,
    ).login(AuthProvider.APPLE, web("signup"))

    private fun tokenServiceAt(time: Instant) = TokenService(
        memberRepository,
        refreshTokenRepository,
        FakeAccessTokenIssuer(),
        AuthSettings(refreshTokenReuseGrace = Duration.ofSeconds(30)),
        clockAt(time),
    )

    private fun clockAt(time: Instant) = Clock.fixed(time, ZoneOffset.UTC)

    private fun notify(type: AppleNotificationType, occurredAt: Instant? = null) {
        apple.registerNotification("payload", AppleNotification(type, "apple-signup", occurredAt))
        authService.receiveAppleNotification("payload")
    }

    private fun signedUp(): Long {
        apple.register("signup", "apple-signup", TOKEN)
        return authService.login(AuthProvider.APPLE, web("signup")).memberId
    }

    private fun web(code: String, name: String? = null) =
        OAuthAuthorization.Web(code, "https://web.example.com/auth/apple/callback", name)

    private fun authServiceWith(members: MemberRepository) =
        authService(listOf(FakeOAuthClient(), apple), members, refreshTokenRepository, CLOCK, events, withdrawalReasons)

    companion object {
        private val NOW = Instant.parse("2026-12-22T03:00:00Z")
        private val CLOCK = Clock.fixed(NOW, ZoneOffset.UTC)
        private val TOKEN = OAuthToken("encrypted-1", "com.example.web")
        private val NEW_TOKEN = OAuthToken("encrypted-2", "com.example.web")
    }
}
