package com.depromeet.checkout.infra.storage.postgresql.auth

import com.depromeet.checkout.core.auth.MemberWithdrawalService
import com.depromeet.checkout.core.auth.RefreshToken
import com.depromeet.checkout.core.auth.RefreshTokenRepository
import com.depromeet.checkout.core.member.AuthProvider
import com.depromeet.checkout.core.member.Member
import com.depromeet.checkout.core.member.MemberAccountService
import com.depromeet.checkout.core.member.MemberRepository
import com.depromeet.checkout.core.member.MemberStatus
import com.depromeet.checkout.core.member.signedUpMember
import com.depromeet.checkout.infra.storage.postgresql.StorageTest
import com.depromeet.checkout.infra.storage.postgresql.transactionalProxy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.config.AutowireCapableBeanFactory
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/**
 * 탈퇴 저장(A-8)이 실제 DB 에서 한 트랜잭션으로 커밋되는지. 저장소 테스트에는 core 서비스가 올라오지 않아
 * [MemberWithdrawalService] 를 직접 만들고, Spring 이 입힌 `@Transactional` 프록시([transactionalProxy])로 부른다.
 */
class MemberWithdrawalStorageTest : StorageTest() {
    @Autowired
    private lateinit var memberRepository: MemberRepository

    @Autowired
    private lateinit var refreshTokenRepository: RefreshTokenRepository

    @Autowired
    private lateinit var beanFactory: AutowireCapableBeanFactory

    @Test
    fun `리프레시 토큰 삭제가 실패하면 탈퇴 저장도 되돌린다`() {
        val member = memberRepository.signUp(
            Member.create("나현", null, NOW),
            AuthProvider.KAKAO,
            "kakao-rollback",
        ).signedUpMember()
        refreshTokenRepository.save(RefreshToken.create(member.id!!, "c".repeat(64), UUID.randomUUID(), NOW))
        val failingTokens = object : RefreshTokenRepository by refreshTokenRepository {
            override fun deleteAllByMemberId(memberId: Long): Int = error("토큰 삭제 실패(테스트)")
        }
        val service = beanFactory.transactionalProxy(
            MemberWithdrawalService(MemberAccountService(memberRepository), failingTokens),
        )

        assertFailsWith<IllegalStateException> { service.withdraw(member.withdraw(NOW.plusSeconds(60))) }

        assertEquals(MemberStatus.ACTIVE, memberRepository.findById(member.id!!)?.status)
        assertNull(memberRepository.findCredentials(member.id!!).single().revokedAt)
        assertEquals(1, countTokens(member.id!!))
    }

    @Test
    fun `탈퇴 저장과 리프레시 토큰 삭제를 함께 커밋한다`() {
        val member = memberRepository.signUp(
            Member.create("나현", null, NOW),
            AuthProvider.KAKAO,
            "kakao-commit",
        ).signedUpMember()
        refreshTokenRepository.save(RefreshToken.create(member.id!!, "d".repeat(64), UUID.randomUUID(), NOW))
        val service = beanFactory.transactionalProxy(
            MemberWithdrawalService(MemberAccountService(memberRepository), refreshTokenRepository),
        )

        service.withdraw(member.withdraw(NOW.plusSeconds(60)))

        assertEquals(MemberStatus.WITHDRAWN, memberRepository.findById(member.id!!)?.status)
        assertEquals(0, countTokens(member.id!!))
    }

    private fun countTokens(memberId: Long): Int = jdbcTemplate.queryForObject(
        "select count(*) from refresh_token where member_id = ?",
        Int::class.java,
        memberId,
    )!!
}
