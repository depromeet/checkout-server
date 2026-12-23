package com.depromeet.checkout.core.auth

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.common.KoreanDay
import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.common.error.CommonError
import com.depromeet.checkout.core.item.itemService
import com.depromeet.checkout.core.member.AuthError
import com.depromeet.checkout.core.member.AuthProvider
import com.depromeet.checkout.core.member.FakeMemberRepository
import com.depromeet.checkout.core.member.Member
import com.depromeet.checkout.core.member.MemberAccountService
import com.depromeet.checkout.core.member.MemberConsentService
import com.depromeet.checkout.core.member.MemberCredential
import com.depromeet.checkout.core.member.MemberRepository
import com.depromeet.checkout.core.member.MemberStatus
import com.depromeet.checkout.core.member.MemberTermsService
import com.depromeet.checkout.core.member.MyInfo
import com.depromeet.checkout.core.member.SignUpResult
import com.depromeet.checkout.core.member.TermsAction
import com.depromeet.checkout.core.member.TermsAgreement
import com.depromeet.checkout.core.member.TermsType
import com.depromeet.checkout.core.member.signedUpMember
import com.depromeet.checkout.core.metric.BehaviorEvent
import com.depromeet.checkout.core.metric.BehaviorEventName
import com.depromeet.checkout.core.metric.BehaviorEventService
import com.depromeet.checkout.core.metric.FakeBehaviorEventRepository
import com.depromeet.checkout.core.metric.FakeWithdrawalReasonRepository
import com.depromeet.checkout.core.metric.WithdrawalReasonRecord
import com.depromeet.checkout.core.metric.WithdrawalReasonService
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AuthServiceTest {
    private val memberRepository = FakeMemberRepository()
    private val kakao = FakeOAuthClient()
    private val refreshTokenRepository = FakeRefreshTokenRepository()
    private val events = FakeBehaviorEventRepository()
    private val withdrawalReasons = FakeWithdrawalReasonRepository()
    private val authService = AuthService(
        listOf(kakao),
        memberRepository,
        MemberAccountService(memberRepository),
        tokenServiceWith(memberRepository),
        Clock.fixed(NOW, ZoneOffset.UTC),
        BehaviorEventService(events, Clock.fixed(NOW, ZoneOffset.UTC)),
        WithdrawalReasonService(withdrawalReasons),
        MemberWithdrawalService(MemberAccountService(memberRepository), refreshTokenRepository),
    )
    private val termsService = MemberTermsService(memberRepository, itemService(), Clock.fixed(NOW, ZoneOffset.UTC))
    private val consentService = MemberConsentService(memberRepository)

    @Test
    fun `처음 보는 카카오 계정이면 회원과 로그인 수단을 만든다`() {
        kakao.register("code", OAuthUser(AuthProvider.KAKAO, "kakao-1", "나현", "user@example.com"))

        val result = authService.login(AuthProvider.KAKAO, OAuthAuthorization.Web("code", REDIRECT_URI))

        assertTrue(result.newMember)
        val member = memberRepository.findById(result.memberId)!!
        assertEquals("나현", member.nickname)
        assertEquals("user@example.com", member.email)
        assertEquals(NOW, member.createdAt)
        assertEquals(result.memberId, memberRepository.findActiveCredential(AuthProvider.KAKAO, "kakao-1")?.memberId)
    }

    @Test
    fun `로그인 요청의 리다이렉트 URI 로 제공자와 인가 코드를 교환한다`() {
        kakao.register("code", OAuthUser(AuthProvider.KAKAO, "kakao-1", "나현", null))

        authService.login(
            AuthProvider.KAKAO,
            OAuthAuthorization.Web("code", "http://localhost:3000/auth/kakao/callback"),
        )

        assertEquals(listOf("http://localhost:3000/auth/kakao/callback"), kakao.redirectUris)
    }

    @Test
    fun `애플 서버 알림은 아직 지원하지 않는 방식으로 거절한다`() {
        val e = assertFailsWith<AppException> { authService.receiveAppleNotification("signed-jwt") }

        assertEquals(AuthError.AUTH_PROVIDER_NOT_SUPPORTED, e.errorCode)
    }

    @Test
    fun `이미 가입한 카카오 계정이면 같은 회원으로 로그인한다`() {
        kakao.register("first", OAuthUser(AuthProvider.KAKAO, "kakao-1", "나현", null))
        kakao.register("second", OAuthUser(AuthProvider.KAKAO, "kakao-1", "바뀐 닉네임", null))
        val first = authService.login(AuthProvider.KAKAO, OAuthAuthorization.Web("first", REDIRECT_URI))

        val second = authService.login(AuthProvider.KAKAO, OAuthAuthorization.Web("second", REDIRECT_URI))

        assertFalse(second.newMember)
        assertEquals(first.memberId, second.memberId)
        assertEquals(1, memberRepository.findCredentials(first.memberId).size)
    }

    @Test
    fun `연결을 끊은 카카오 계정으로 로그인하면 새 회원으로 가입한다`() {
        val oldMember = memberRepository.save(Member.create("예전 회원", null, NOW))
        memberRepository.saveCredential(
            MemberCredential.create(oldMember.id!!, AuthProvider.KAKAO, "kakao-1", NOW).copy(revokedAt = NOW),
        )
        kakao.register("code", OAuthUser(AuthProvider.KAKAO, "kakao-1", "나현", null))

        val result = authService.login(AuthProvider.KAKAO, OAuthAuthorization.Web("code", REDIRECT_URI))

        assertTrue(result.newMember)
        assertNotEquals(oldMember.id, result.memberId)
    }

    @Test
    fun `가입하는 사이 같은 카카오 계정이 먼저 가입하면 그 회원으로 로그인한다`() {
        kakao.register("code", OAuthUser(AuthProvider.KAKAO, "kakao-1", "나현", null))
        var otherTab: Member? = null
        val members = object : MemberRepository by memberRepository {
            override fun signUp(member: Member, provider: AuthProvider, providerUserId: String): SignUpResult {
                otherTab =
                    memberRepository.signUp(Member.create("다른 탭", null, NOW), provider, providerUserId).signedUpMember()
                return memberRepository.signUp(member, provider, providerUserId)
            }
        }

        val result = authServiceWith(members).login(AuthProvider.KAKAO, OAuthAuthorization.Web("code", REDIRECT_URI))

        assertEquals(otherTab?.id, result.memberId)
        assertFalse(result.newMember)
    }

    @Test
    fun `카카오 닉네임이 없으면 기본 닉네임으로 가입한다`() {
        kakao.register("code", OAuthUser(AuthProvider.KAKAO, "kakao-1", null, null))

        val result = authService.login(AuthProvider.KAKAO, OAuthAuthorization.Web("code", REDIRECT_URI))

        assertEquals("회원", memberRepository.findById(result.memberId)!!.nickname)
    }

    @Test
    fun `카카오 닉네임이 30자를 넘으면 30자까지만 쓴다`() {
        kakao.register("code", OAuthUser(AuthProvider.KAKAO, "kakao-1", "가".repeat(40), null))

        val result = authService.login(AuthProvider.KAKAO, OAuthAuthorization.Web("code", REDIRECT_URI))

        assertEquals("가".repeat(30), memberRepository.findById(result.memberId)!!.nickname)
    }

    @Test
    fun `카카오가 인가 코드를 거절하면 회원을 만들지 않는다`() {
        val error =
            assertFailsWith<AppException> {
                authService.login(AuthProvider.KAKAO, OAuthAuthorization.Web("unknown", REDIRECT_URI))
            }

        assertEquals(AuthError.AUTH_INVALID_OAUTH_CODE, error.errorCode)
        assertEquals(null, memberRepository.findActiveCredential(AuthProvider.KAKAO, "kakao-1"))
    }

    @Test
    fun `필수 약관에 동의하지 않은 회원은 로그인 결과에 약관 동의가 필요하다고 알린다`() {
        kakao.register("code", OAuthUser(AuthProvider.KAKAO, "kakao-1", "나현", null))

        val result = authService.login(AuthProvider.KAKAO, OAuthAuthorization.Web("code", REDIRECT_URI))

        assertTrue(result.termsAgreementRequired)
    }

    @Test
    fun `약관에 동의하면 종류와 현재 버전과 동의 시각을 기록한다`() {
        val memberId = signedUpMemberId()

        termsService.agreeToTerms(memberId, ALL_TERMS)

        assertEquals(
            TermsType.entries.map { Triple(it, it.currentVersion, NOW) }.toSet(),
            termsAgreements(memberId).map { Triple(it.type, it.version, it.at) }.toSet(),
        )
        assertTrue(termsAgreements(memberId).all { it.action == TermsAction.AGREED })
        assertEquals(NOW, memberRepository.findById(memberId)!!.updatedAt)
    }

    @Test
    fun `동의를 철회한 필수 약관은 다음 로그인에서 다시 동의해야 하고 다시 동의하면 기록을 더한다`() {
        kakao.register("first", OAuthUser(AuthProvider.KAKAO, "kakao-1", "나현", null))
        kakao.register("second", OAuthUser(AuthProvider.KAKAO, "kakao-1", "나현", null))
        val memberId = authService.login(AuthProvider.KAKAO, OAuthAuthorization.Web("first", REDIRECT_URI)).memberId
        termsService.agreeToTerms(memberId, ALL_TERMS)
        memberRepository.appendTermsAgreements(
            memberId,
            listOf(TermsAgreement(TermsType.SERVICE, TermsType.SERVICE.currentVersion, TermsAction.WITHDRAWN, NOW)),
            NOW,
        )

        val result = authService.login(AuthProvider.KAKAO, OAuthAuthorization.Web("second", REDIRECT_URI))
        termsService.agreeToTerms(memberId, ALL_TERMS)

        assertTrue(result.termsAgreementRequired)
        assertEquals(
            listOf(
                TermsAction.AGREED,
                TermsAction.AGREED,
                TermsAction.AGREED,
                TermsAction.WITHDRAWN,
                TermsAction.AGREED,
            ),
            termsAgreements(memberId).map { it.action },
        )
    }

    @Test
    fun `필수 약관에 모두 동의한 회원은 다음 로그인에서 약관 동의가 필요 없다`() {
        kakao.register("first", OAuthUser(AuthProvider.KAKAO, "kakao-1", "나현", null))
        kakao.register("second", OAuthUser(AuthProvider.KAKAO, "kakao-1", "나현", null))
        val memberId = authService.login(AuthProvider.KAKAO, OAuthAuthorization.Web("first", REDIRECT_URI)).memberId
        termsService.agreeToTerms(memberId, ALL_TERMS)

        val result = authService.login(AuthProvider.KAKAO, OAuthAuthorization.Web("second", REDIRECT_URI))

        assertFalse(result.termsAgreementRequired)
    }

    @Test
    fun `동의하지 않은 필수 약관이 빠져 있으면 거절하고 아무것도 기록하지 않는다`() {
        val memberId = signedUpMemberId()

        val error = assertFailsWith<AppException> { termsService.agreeToTerms(memberId, setOf(TermsType.SERVICE)) }

        assertEquals(AuthError.AUTH_REQUIRED_TERMS_NOT_AGREED, error.errorCode)
        assertEquals("memberId=$memberId, missing=PRIVACY,AI_TRANSFER", error.detail)
        assertTrue(termsAgreements(memberId).isEmpty())
    }

    @Test
    fun `외부 AI 전송 동의가 빠져 있으면 거절하고 다음 로그인에서도 약관 동의가 필요하다`() {
        kakao.register("first", OAuthUser(AuthProvider.KAKAO, "kakao-1", "나현", null))
        kakao.register("second", OAuthUser(AuthProvider.KAKAO, "kakao-1", "나현", null))
        val memberId = authService.login(AuthProvider.KAKAO, OAuthAuthorization.Web("first", REDIRECT_URI)).memberId

        val error = assertFailsWith<AppException> {
            termsService.agreeToTerms(memberId, setOf(TermsType.SERVICE, TermsType.PRIVACY))
        }
        val result = authService.login(AuthProvider.KAKAO, OAuthAuthorization.Web("second", REDIRECT_URI))

        assertEquals(AuthError.AUTH_REQUIRED_TERMS_NOT_AGREED, error.errorCode)
        assertTrue(termsAgreements(memberId).isEmpty())
        assertTrue(result.termsAgreementRequired)
    }

    @Test
    fun `외부 AI 전송 동의를 철회한 회원은 다음 로그인에서 약관 동의가 필요 없다`() {
        kakao.register("first", OAuthUser(AuthProvider.KAKAO, "kakao-1", "나현", null))
        kakao.register("second", OAuthUser(AuthProvider.KAKAO, "kakao-1", "나현", null))
        val memberId = authService.login(AuthProvider.KAKAO, OAuthAuthorization.Web("first", REDIRECT_URI)).memberId
        termsService.agreeToTerms(memberId, ALL_TERMS)
        termsService.withdrawTerms(memberId, TermsType.AI_TRANSFER)

        val result = authService.login(AuthProvider.KAKAO, OAuthAuthorization.Web("second", REDIRECT_URI))

        assertFalse(result.termsAgreementRequired)
        assertFalse(consentService.isAiTransferAllowed(memberId))
    }

    @Test
    fun `외부 AI 전송에 동의한 적 없는 회원이 철회해도 기록하지 않고 가입이 끝나지 않는다`() {
        val memberId = signedUpMemberId()

        termsService.withdrawTerms(memberId, TermsType.AI_TRANSFER)
        val error = assertFailsWith<AppException> {
            termsService.agreeToTerms(memberId, setOf(TermsType.SERVICE, TermsType.PRIVACY))
        }

        assertEquals(AuthError.AUTH_REQUIRED_TERMS_NOT_AGREED, error.errorCode)
        assertTrue(termsAgreements(memberId).isEmpty())
    }

    @Test
    fun `이미 동의한 약관에 다시 동의해도 한 번만 기록한다`() {
        val memberId = signedUpMemberId()
        termsService.agreeToTerms(memberId, ALL_TERMS)

        termsService.agreeToTerms(memberId, ALL_TERMS)

        assertEquals(3, termsAgreements(memberId).size)
    }

    @Test
    fun `회원 행이 없으면 약관 동의를 로그인이 필요하다고 거절한다`() {
        val error = assertFailsWith<AppException> {
            termsService.agreeToTerms(999, ALL_TERMS)
        }

        assertEquals(AuthError.AUTH_UNAUTHORIZED, error.errorCode)
    }

    @Test
    fun `내 정보는 닉네임 로그인 방식 가린 이메일 가입 시각과 약관 상태를 준다`() {
        kakao.register("me", OAuthUser(AuthProvider.KAKAO, "kakao-me", "나현", "hyeon@kakao.com"))
        val memberId = authService.login(AuthProvider.KAKAO, OAuthAuthorization.Web("me", REDIRECT_URI)).memberId

        val info = termsService.myInfo(memberId)

        assertEquals(
            MyInfo(
                memberId = memberId,
                nickname = "나현",
                loginProvider = AuthProvider.KAKAO,
                email = "hy****@kakao.com",
                joinedAt = NOW,
                termsAgreementRequired = true,
                aiTransferAgreed = false,
            ),
            info,
        )
    }

    @Test
    fun `외부 AI 전송 동의를 철회하면 내 정보의 aiTransferAgreed 만 거짓이 되고 termsAgreementRequired 는 그대로다`() {
        val memberId = signedUpMemberId()
        termsService.agreeToTerms(memberId, ALL_TERMS)
        val beforeWithdrawal = termsService.myInfo(memberId)

        termsService.withdrawTerms(memberId, TermsType.AI_TRANSFER)
        val afterWithdrawal = termsService.myInfo(memberId)

        assertTrue(beforeWithdrawal.aiTransferAgreed)
        assertFalse(beforeWithdrawal.termsAgreementRequired)
        assertFalse(afterWithdrawal.aiTransferAgreed)
        assertFalse(afterWithdrawal.termsAgreementRequired)
    }

    @Test
    fun `필수 약관 동의가 남았고 철회하지 않은 회원은 aiTransferAgreed 가 참이고 termsAgreementRequired 도 참이다`() {
        val memberId = signedUpMemberId()
        termsService.agreeToTerms(memberId, ALL_TERMS)
        memberRepository.appendTermsAgreements(
            memberId,
            listOf(TermsAgreement(TermsType.PRIVACY, "1", TermsAction.WITHDRAWN, NOW)),
            NOW,
        )

        val info = termsService.myInfo(memberId)

        assertTrue(info.aiTransferAgreed)
        assertTrue(info.termsAgreementRequired)
        assertFalse(consentService.isAiTransferAllowed(memberId))
    }

    @Test
    fun `이메일이 없으면 내 정보의 이메일은 null 이다`() {
        val memberId = signedUpMemberId()

        assertNull(termsService.myInfo(memberId).email)
    }

    @Test
    fun `이메일 앞부분이 두 글자 이하면 그 글자를 남기고 가린다`() {
        assertEquals("a****@kakao.com", MyInfo.maskEmail("a@kakao.com"))
        assertEquals("ab****@kakao.com", MyInfo.maskEmail("ab@kakao.com"))
    }

    @Test
    fun `회원 행이 없으면 내 정보를 로그인이 필요하다고 거절한다`() {
        val error = assertFailsWith<AppException> { termsService.myInfo(999) }

        assertEquals(AuthError.AUTH_UNAUTHORIZED, error.errorCode)
    }

    @Test
    fun `외부 AI 전송 동의를 철회하면 철회 기록을 더하고 외부 AI 로 보낼 수 없다`() {
        val memberId = signedUpMemberId()
        termsService.agreeToTerms(memberId, ALL_TERMS)

        termsService.withdrawTerms(memberId, TermsType.AI_TRANSFER)

        assertEquals(TermsAction.WITHDRAWN, termsAgreements(memberId).last().action)
        assertFalse(consentService.isAiTransferAllowed(memberId))
    }

    @Test
    fun `이미 철회한 외부 AI 전송 동의를 다시 철회해도 기록을 더하지 않는다`() {
        val memberId = signedUpMemberId()
        termsService.agreeToTerms(memberId, ALL_TERMS)
        termsService.withdrawTerms(memberId, TermsType.AI_TRANSFER)
        val recorded = termsAgreements(memberId).size

        termsService.withdrawTerms(memberId, TermsType.AI_TRANSFER)

        assertEquals(recorded, termsAgreements(memberId).size)
    }

    @Test
    fun `외부 AI 전송 동의가 아닌 약관은 철회를 400 으로 거절하고 기록하지 않는다`() {
        val memberId = signedUpMemberId()
        termsService.agreeToTerms(memberId, ALL_TERMS)

        val error = assertFailsWith<AppException> { termsService.withdrawTerms(memberId, TermsType.SERVICE) }

        assertEquals(CommonError.INVALID_INPUT, error.errorCode)
        assertEquals(3, termsAgreements(memberId).size)
    }

    @Test
    fun `철회한 뒤 약관 동의로 외부 AI 전송에 다시 동의하면 동의 기록을 더하고 다시 보낼 수 있다`() {
        val memberId = signedUpMemberId()
        termsService.agreeToTerms(memberId, ALL_TERMS)
        termsService.withdrawTerms(memberId, TermsType.AI_TRANSFER)

        termsService.agreeToTerms(memberId, setOf(TermsType.AI_TRANSFER))

        assertEquals(TermsAction.AGREED, termsAgreements(memberId).last().action)
        assertTrue(consentService.isAiTransferAllowed(memberId))
    }

    @Test
    fun `약관 동의 상태는 종류마다 상태를 준다`() {
        val memberId = signedUpMemberId()
        termsService.agreeToTerms(memberId, ALL_TERMS)

        val statuses = termsService.termsAgreementStatuses(memberId)

        assertEquals(listOf(TermsType.SERVICE, TermsType.PRIVACY, TermsType.AI_TRANSFER), statuses.map { it.type })
        assertTrue(statuses.all { it.agreed && it.required })
    }

    @Test
    fun `회원 행이 없으면 철회와 약관 동의 상태를 로그인이 필요하다고 거절한다`() {
        val withdraw = assertFailsWith<AppException> { termsService.withdrawTerms(999, TermsType.AI_TRANSFER) }
        val statuses = assertFailsWith<AppException> { termsService.termsAgreementStatuses(999) }

        assertEquals(AuthError.AUTH_UNAUTHORIZED, withdraw.errorCode)
        assertEquals(AuthError.AUTH_UNAUTHORIZED, statuses.errorCode)
    }

    @Test
    fun `탈퇴하면 회원은 탈퇴 상태가 되고 로그인 수단은 연결을 끊은 상태가 된다`() {
        val memberId = signedUpMemberId()

        authService.withdraw(memberId, setOf(WithdrawalReason.OTHER))

        val member = memberRepository.findById(memberId)!!
        assertEquals(MemberStatus.WITHDRAWN, member.status)
        assertEquals(NOW, member.withdrawnAt)
        assertEquals(listOf(NOW), memberRepository.findCredentials(memberId).map { it.revokedAt })
    }

    @Test
    fun `탈퇴하면 카카오 연결을 끊는다`() {
        val memberId = signedUpMemberId()

        authService.withdraw(memberId, setOf(WithdrawalReason.OTHER))

        assertEquals(listOf("kakao-signup"), kakao.unlinkedUserIds)
    }

    @Test
    fun `탈퇴하면 다른 기기의 것까지 회원의 리프레시 토큰을 모두 지운다`() {
        val memberId = signedUpMemberId()
        authService.login(AuthProvider.KAKAO, OAuthAuthorization.Web("signup", REDIRECT_URI))

        authService.withdraw(memberId, setOf(WithdrawalReason.OTHER))

        assertEquals(emptyList(), refreshTokenRepository.findAll(memberId))
    }

    @Test
    fun `카카오 연결 끊기가 실패하면 아무것도 바꾸지 않고 실패한다`() {
        val memberId = signedUpMemberId()
        kakao.unlinkFails = true

        val error = assertFailsWith<AppException> { authService.withdraw(memberId, setOf(WithdrawalReason.OTHER)) }

        assertEquals(AuthError.AUTH_OAUTH_UNAVAILABLE, error.errorCode)
        assertEquals(MemberStatus.ACTIVE, memberRepository.findById(memberId)!!.status)
        assertNull(memberRepository.findCredentials(memberId).single().revokedAt)
        assertEquals(1, refreshTokenRepository.findAll(memberId).size)
        assertEquals(emptyList(), events.all())
    }

    @Test
    fun `카카오 연결 끊기가 실패한 뒤 다시 요청하면 탈퇴한다`() {
        val memberId = signedUpMemberId()
        kakao.unlinkFails = true
        assertFailsWith<AppException> { authService.withdraw(memberId, setOf(WithdrawalReason.OTHER)) }
        kakao.unlinkFails = false

        authService.withdraw(memberId, setOf(WithdrawalReason.OTHER))

        assertEquals(MemberStatus.WITHDRAWN, memberRepository.findById(memberId)!!.status)
    }

    @Test
    fun `탈퇴한 뒤 같은 카카오 계정으로 로그인하면 새 회원으로 가입한다`() {
        val oldMemberId = signedUpMemberId()
        authService.withdraw(oldMemberId, setOf(WithdrawalReason.OTHER))

        val result = authService.login(AuthProvider.KAKAO, OAuthAuthorization.Web("signup", REDIRECT_URI))

        assertTrue(result.newMember)
        assertNotEquals(oldMemberId, result.memberId)
    }

    @Test
    fun `탈퇴 이벤트는 회원 번호와 남기고 탈퇴 사유는 넣지 않는다`() {
        val memberId = signedUpMemberId()

        authService.withdraw(
            memberId,
            setOf(WithdrawalReason.CHAT_HARD_TO_FIND, WithdrawalReason.USE_LESS_THAN_EXPECTED),
        )

        assertEquals(
            listOf(BehaviorEvent(BehaviorEventName.MEMBER_WITHDRAWN, memberId, emptyMap(), NOW)),
            events.all(),
        )
    }

    @Test
    fun `탈퇴 사유는 회원 번호 없이 한국 시간 탈퇴 날짜와 따로 남긴다`() {
        authService.withdraw(
            signedUpMemberId(),
            setOf(WithdrawalReason.USE_LESS_THAN_EXPECTED, WithdrawalReason.CHAT_HARD_TO_FIND),
        )

        assertEquals(
            listOf(
                WithdrawalReasonRecord(listOf("CHAT_HARD_TO_FIND", "USE_LESS_THAN_EXPECTED"), KoreanDay.date(NOW)),
            ),
            withdrawalReasons.all(),
        )
    }

    @Test
    fun `탈퇴를 저장하고 사유를 남기기 전에 자정이 지나도 사유의 날짜는 회원의 탈퇴 날짜다`() {
        val memberId = signedUpMemberId()
        // 한국 시간 11월 21일 23:59:59 에서 시작해 읽을 때마다 1초씩 흐른다.
        val clock = object : Clock() {
            private val time = FixedClock(Instant.parse("2026-11-21T14:59:59Z"))

            override fun instant(): Instant = time.instant().also { time.advance(Duration.ofSeconds(1)) }

            override fun getZone(): ZoneId = ZoneOffset.UTC

            override fun withZone(zone: ZoneId): Clock = this
        }

        authServiceWith(memberRepository, clock).withdraw(memberId, setOf(WithdrawalReason.OTHER))

        assertEquals(LocalDate.of(2026, 11, 21), withdrawalReasons.all().single().withdrawnOn)
        assertEquals(LocalDate.of(2026, 11, 21), KoreanDay.date(memberRepository.findById(memberId)!!.withdrawnAt!!))
    }

    @Test
    fun `탈퇴 사유를 남기지 못해도 탈퇴는 끝난다`() {
        val memberId = signedUpMemberId()
        withdrawalReasons.failing = true

        authService.withdraw(memberId, setOf(WithdrawalReason.OTHER))

        assertEquals(MemberStatus.WITHDRAWN, memberRepository.findById(memberId)?.status)
    }

    @Test
    fun `카카오 연결을 끊는 동안 같은 회원의 다른 탈퇴가 먼저 끝나면 탈퇴 이벤트와 사유를 다시 남기지 않는다`() {
        val memberId = signedUpMemberId()
        kakao.duringNextUnlink = { authService.withdraw(memberId, setOf(WithdrawalReason.OTHER)) }

        authService.withdraw(memberId, setOf(WithdrawalReason.CHAT_HARD_TO_FIND))

        assertEquals(1, events.all().size)
        assertEquals(listOf(listOf("OTHER")), withdrawalReasons.all().map { it.reasons })
    }

    @Test
    fun `탈퇴 이벤트를 남기지 못해도 탈퇴는 성공한다`() {
        val memberId = signedUpMemberId()
        events.failing = true

        authService.withdraw(memberId, setOf(WithdrawalReason.OTHER))

        assertEquals(MemberStatus.WITHDRAWN, memberRepository.findById(memberId)!!.status)
        assertEquals(emptyList(), refreshTokenRepository.findAll(memberId))
    }

    @Test
    fun `탈퇴 사유가 없으면 400 으로 거절한다`() {
        val memberId = signedUpMemberId()

        val error = assertFailsWith<AppException> { authService.withdraw(memberId, emptySet()) }

        assertEquals(CommonError.INVALID_INPUT, error.errorCode)
        assertEquals(MemberStatus.ACTIVE, memberRepository.findById(memberId)!!.status)
    }

    @Test
    fun `이미 탈퇴한 회원이면 로그인이 필요하다고 거절한다`() {
        val memberId = signedUpMemberId()
        authService.withdraw(memberId, setOf(WithdrawalReason.OTHER))

        val error = assertFailsWith<AppException> { authService.withdraw(memberId, setOf(WithdrawalReason.OTHER)) }

        assertEquals(AuthError.AUTH_UNAUTHORIZED, error.errorCode)
    }

    private fun termsAgreements(memberId: Long): List<TermsAgreement> =
        memberRepository.findById(memberId)!!.termsAgreements

    private fun signedUpMemberId(): Long {
        kakao.register("signup", OAuthUser(AuthProvider.KAKAO, "kakao-signup", "나현", null))
        return authService.login(AuthProvider.KAKAO, OAuthAuthorization.Web("signup", REDIRECT_URI)).memberId
    }

    /** 회원 저장소(와 시계)만 바꾼 [AuthService]. 나머지는 이 테스트의 가짜 구현을 같이 쓴다. */
    private fun authServiceWith(members: MemberRepository, clock: Clock = Clock.fixed(NOW, ZoneOffset.UTC)) =
        AuthService(
            listOf(kakao),
            members,
            MemberAccountService(members),
            tokenServiceWith(members),
            clock,
            BehaviorEventService(events, Clock.fixed(NOW, ZoneOffset.UTC)),
            WithdrawalReasonService(withdrawalReasons),
            MemberWithdrawalService(MemberAccountService(members), refreshTokenRepository),
        )

    private fun tokenServiceWith(members: MemberRepository) = TokenService(
        members,
        refreshTokenRepository,
        FakeAccessTokenIssuer(),
        AuthSettings(refreshTokenReuseGrace = Duration.ofSeconds(30)),
        Clock.fixed(NOW, ZoneOffset.UTC),
    )

    companion object {
        private val NOW = Instant.parse("2026-11-21T03:00:00Z")
        private const val REDIRECT_URI = "https://web.example.com/auth/kakao/callback"
        private val ALL_TERMS = TermsType.entries.toSet()
    }
}
