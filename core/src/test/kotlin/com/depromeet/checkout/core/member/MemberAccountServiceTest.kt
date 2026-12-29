package com.depromeet.checkout.core.member

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class MemberAccountServiceTest {
    private val members = FakeMemberRepository()
    private val service = MemberAccountService(members)

    @Test
    fun `탈퇴하고 같은 계정으로 다시 가입한 회원은 예전 회원 ID 도 함께 준다`() {
        val first = members.signUpAgreed("kakao-1")
        val second = members.withdrawAndSignUpAgain(first)
        val third = members.withdrawAndSignUpAgain(second)

        val ids = service.sameAccountMemberIds(third)

        assertEquals(setOf(first, second, third), ids)
    }

    @Test
    fun `다른 계정으로 가입한 회원은 넣지 않는다`() {
        val other = members.signUpAgreed("kakao-2")
        members.withdrawAndSignUpAgain(other)
        val memberId = members.signUpAgreed("kakao-1")

        val ids = service.sameAccountMemberIds(memberId)

        assertEquals(setOf(memberId), ids)
    }

    @Test
    fun `로그인 수단이 없는 회원도 자신은 준다`() {
        val memberId = members.save(agreedMember()).id!!

        val ids = service.sameAccountMemberIds(memberId)

        assertEquals(setOf(memberId), ids)
    }
}
