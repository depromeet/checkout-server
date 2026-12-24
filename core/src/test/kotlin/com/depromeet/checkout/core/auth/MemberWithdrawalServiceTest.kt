package com.depromeet.checkout.core.auth

import com.depromeet.checkout.core.member.AuthProvider
import com.depromeet.checkout.core.member.FakeMemberRepository
import com.depromeet.checkout.core.member.Member
import com.depromeet.checkout.core.member.MemberAccountService
import com.depromeet.checkout.core.member.MemberStatus
import com.depromeet.checkout.core.member.signedUpMember
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MemberWithdrawalServiceTest {
    private val memberRepository = FakeMemberRepository()
    private val refreshTokenRepository = FakeRefreshTokenRepository()
    private val service = MemberWithdrawalService(MemberAccountService(memberRepository), refreshTokenRepository)

    @Test
    fun `탈퇴를 저장하면 공유 시트를 포함해 회원의 리프레시 토큰을 모두 지우고 참을 돌려준다`() {
        val member = memberRepository.signUp(
            Member.create("나현", null, NOW),
            AuthProvider.KAKAO,
            "kakao-1",
        ).signedUpMember()
        val web = UUID.randomUUID()
        refreshTokenRepository.save(RefreshToken.create(member.id!!, "a".repeat(64), web, NOW))
        refreshTokenRepository.save(RefreshToken.create(member.id!!, "b".repeat(64), UUID.randomUUID(), NOW, web))

        val withdrawn = service.withdraw(member.withdraw(LATER))

        assertTrue(withdrawn)
        assertEquals(MemberStatus.WITHDRAWN, memberRepository.findById(member.id!!)!!.status)
        assertEquals(emptyList(), refreshTokenRepository.findAll(member.id!!))
    }

    @Test
    fun `이미 탈퇴한 회원이면 토큰을 지우지 않고 거짓을 돌려준다`() {
        val member = memberRepository.signUp(
            Member.create("나현", null, NOW),
            AuthProvider.KAKAO,
            "kakao-1",
        ).signedUpMember()
        memberRepository.withdraw(member.withdraw(NOW))
        refreshTokenRepository.save(RefreshToken.create(member.id!!, "a".repeat(64), UUID.randomUUID(), NOW))

        val withdrawn = service.withdraw(member.withdraw(LATER))

        assertFalse(withdrawn)
        assertEquals(1, refreshTokenRepository.findAll(member.id!!).size)
    }

    companion object {
        private val NOW = Instant.parse("2026-12-05T03:00:00Z")
        private val LATER = NOW.plusSeconds(60)
    }
}
