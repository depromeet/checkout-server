package com.depromeet.checkout.core.member

import com.depromeet.checkout.core.common.error.AppException
import org.junit.jupiter.api.Test
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class MemberStatusServiceTest {
    private val memberRepository = FakeMemberRepository()
    private val service = MemberStatusService(memberRepository)

    @Test
    fun `필수 약관에 동의한 활성 회원이면 가입을 마친 회원으로 통과한다`() {
        val member = memberRepository.save(agreedMember())

        val active = service.requireActive(member.id!!)

        assertEquals(ActiveMember(member.id!!, signupCompleted = true), active)
    }

    @Test
    fun `필수 약관 동의가 남은 활성 회원은 통과하지만 가입을 마치지 않은 회원이다`() {
        val member = memberRepository.save(Member.create("나현", null, NOW))

        val active = service.requireActive(member.id!!)

        assertEquals(ActiveMember(member.id!!, signupCompleted = false), active)
    }

    @Test
    fun `외부 AI 전송 동의를 철회한 회원도 가입을 마친 회원이다`() {
        val member = memberRepository.save(aiTransferWithdrawnMember())

        val active = service.requireActive(member.id!!)

        assertEquals(ActiveMember(member.id!!, signupCompleted = true), active)
    }

    @Test
    fun `탈퇴한 회원이면 로그인이 필요하다고 거절한다`() {
        val member = memberRepository.save(Member.create("나현", null, NOW).withdraw(NOW))

        val error = assertFailsWith<AppException> { service.requireActive(member.id!!) }

        assertEquals(AuthError.AUTH_UNAUTHORIZED, error.errorCode)
    }

    @Test
    fun `회원 행이 없으면 로그인이 필요하다고 거절한다`() {
        val error = assertFailsWith<AppException> { service.requireActive(999) }

        assertEquals(AuthError.AUTH_UNAUTHORIZED, error.errorCode)
    }

    companion object {
        private val NOW = Instant.parse("2026-12-05T03:00:00Z")
    }
}
