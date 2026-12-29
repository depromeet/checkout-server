package com.depromeet.checkout.core.member

import com.depromeet.checkout.core.common.error.AppException
import org.junit.jupiter.api.Test
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MemberConsentServiceTest {
    private val members = FakeMemberRepository()
    private val service = MemberConsentService(members)

    @Test
    fun `필수 약관에 모두 동의한 회원은 외부 AI 로 보낼 수 있고 검사를 통과한다`() {
        val memberId = members.save(agreedMember()).id!!

        service.requireAiTransferAllowed(memberId)

        assertTrue(service.isAiTransferAllowed(memberId))
    }

    @Test
    fun `외부 AI 전송 동의를 철회한 회원은 보낼 수 없고 검사에서 403 으로 막는다`() {
        val memberId = members.save(aiTransferWithdrawnMember()).id!!

        val error = assertFailsWith<AppException> { service.requireAiTransferAllowed(memberId) }

        assertEquals(AuthError.AUTH_TERMS_AGREEMENT_REQUIRED, error.errorCode)
        assertTrue(error.detail.orEmpty().endsWith("reason=AI_TRANSFER_WITHDRAWN, missing="), error.detail)
        assertFalse(service.isAiTransferAllowed(memberId))
    }

    @Test
    fun `필수 약관 동의가 남은 회원은 외부 AI 로 보낼 수 없다`() {
        val memberId = members.save(Member.create("회원", null, NOW)).id!!

        assertFalse(service.isAiTransferAllowed(memberId))
    }

    @Test
    fun `외부 AI 전송 동의 기록이 없는 회원은 보낼 수 없고 검사에서 403 으로 막는다`() {
        val agreements = listOf(TermsType.SERVICE, TermsType.PRIVACY)
            .map { TermsAgreement(it, it.currentVersion, TermsAction.AGREED, NOW) }
        val memberId = members.save(Member.create("회원", null, NOW).copy(termsAgreements = agreements)).id!!

        val error = assertFailsWith<AppException> { service.requireAiTransferAllowed(memberId) }

        assertEquals(AuthError.AUTH_TERMS_AGREEMENT_REQUIRED, error.errorCode)
        assertFalse(service.isAiTransferAllowed(memberId))
        assertFalse(service.isAiTransferAllowedLocked(memberId))
    }

    @Test
    fun `회원 행이 없으면 외부 AI 로 보낼 수 없고 검사는 로그인이 필요하다고 거절한다`() {
        val error = assertFailsWith<AppException> { service.requireAiTransferAllowed(999) }

        assertEquals(AuthError.AUTH_UNAUTHORIZED, error.errorCode)
        assertFalse(service.isAiTransferAllowed(999))
    }

    @Test
    fun `회원 행을 잠그고 확인해도 같은 기준이다`() {
        val agreed = members.save(agreedMember()).id!!
        val withdrawn = members.save(aiTransferWithdrawnMember()).id!!

        assertTrue(service.isAiTransferAllowedLocked(agreed))
        assertFalse(service.isAiTransferAllowedLocked(withdrawn))
        assertFalse(service.isAiTransferAllowedLocked(999))
    }

    companion object {
        private val NOW = Instant.parse("2026-12-04T03:00:00Z")
    }
}
