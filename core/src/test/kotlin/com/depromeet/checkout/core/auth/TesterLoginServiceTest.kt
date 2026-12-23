package com.depromeet.checkout.core.auth

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.common.error.CommonError
import com.depromeet.checkout.core.member.AuthProvider
import com.depromeet.checkout.core.member.FakeMemberRepository
import com.depromeet.checkout.core.member.MemberStatus
import com.depromeet.checkout.core.member.TermsType
import com.depromeet.checkout.core.member.memberTermsService
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class TesterLoginServiceTest {
    private val memberRepository = FakeMemberRepository()
    private val refreshTokenRepository = FakeRefreshTokenRepository()
    private val clock = Clock.fixed(Instant.parse("2026-12-23T03:00:00Z"), ZoneOffset.UTC)
    private val authService =
        authService(listOf(FakeTesterOAuthClient()), memberRepository, refreshTokenRepository, clock)
    private val termsService = memberTermsService(memberRepository, clock = clock)
    private val testerLoginService = TesterLoginService(authService, termsService)

    @Test
    fun `처음 부르면 테스트 회원을 만들고 약관에 모두 동의한 상태로 토큰을 준다`() {
        val result = testerLoginService.login(3)

        assertTrue(result.newMember)
        assertFalse(result.termsAgreementRequired)
        val member = memberRepository.findById(result.memberId)!!
        assertEquals("테스터3", member.nickname)
        assertTrue(member.missingRequiredTerms().isEmpty())
        assertTrue(member.isAiTransferAllowed())
        assertEquals(1, refreshTokenRepository.findAll(result.memberId).size)
    }

    @Test
    fun `같은 번호로 다시 부르면 같은 회원이다`() {
        val first = testerLoginService.login(1)

        val second = testerLoginService.login(1)

        assertFalse(second.newMember)
        assertEquals(first.memberId, second.memberId)
    }

    @Test
    fun `번호마다 다른 회원이다`() {
        val memberIds = (listOf(null) + (1..5)).map { testerLoginService.login(it).memberId }

        assertEquals(6, memberIds.toSet().size)
    }

    @Test
    fun `번호를 비우면 공용 회원이다`() {
        val shared = testerLoginService.login(null)

        assertEquals("테스터 공용", memberRepository.findById(shared.memberId)!!.nickname)
    }

    @Test
    fun `번호가 1 부터 5 가 아니면 거절하고 회원을 만들지 않는다`() {
        for (number in listOf(0, 6, -1)) {
            val error = assertFailsWith<AppException> { testerLoginService.login(number) }
            assertEquals(CommonError.INVALID_INPUT, error.errorCode)
            assertEquals(null, memberRepository.findActiveCredential(AuthProvider.TESTER, "tester-$number"))
        }
    }

    @Test
    fun `AI 전송 동의를 철회한 테스트 회원은 다시 발급해도 철회한 상태 그대로다`() {
        val memberId = testerLoginService.login(1).memberId
        termsService.withdrawTerms(memberId, TermsType.AI_TRANSFER)

        testerLoginService.login(1)

        assertFalse(memberRepository.findById(memberId)!!.isAiTransferAllowed())
    }

    @Test
    fun `테스트 회원도 탈퇴할 수 있다`() {
        val memberId = testerLoginService.login(1).memberId

        authService.withdraw(memberId, setOf(WithdrawalReason.OTHER))

        assertEquals(MemberStatus.WITHDRAWN, memberRepository.findById(memberId)!!.status)
    }

    @Test
    fun `탈퇴한 번호로 다시 부르면 새 회원이다`() {
        val withdrawnId = testerLoginService.login(1).memberId
        authService.withdraw(withdrawnId, setOf(WithdrawalReason.OTHER))

        val result = testerLoginService.login(1)

        assertTrue(result.newMember)
        assertNotEquals(withdrawnId, result.memberId)
    }
}
