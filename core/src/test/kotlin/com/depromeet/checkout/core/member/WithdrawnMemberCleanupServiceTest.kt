package com.depromeet.checkout.core.member

import com.depromeet.checkout.core.common.FixedClock
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import java.time.Duration
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@ExtendWith(OutputCaptureExtension::class)
class WithdrawnMemberCleanupServiceTest {
    private val clock = FixedClock(NOW)
    private val members = FakeMemberRepository()
    private val calls = mutableListOf<Long>()
    private var failingMemberId: Long? = null
    private val service = WithdrawnMemberCleanupService(
        members,
        listOf(
            MemberRetentionExpiredListener { calls += it },
            MemberRetentionExpiredListener { if (it == failingMemberId) error(SECRET) },
        ),
        clock,
    )

    @Test
    fun `탈퇴한 지 30일이 지난 회원의 데이터를 지우게 하고 회원과 로그인 수단을 지운다`() {
        val memberId = withdrawnMember("kakao-1")
        clock.advance(RETENTION.plusSeconds(1))

        val deleted = service.deleteExpired()

        assertEquals(1, deleted)
        assertEquals(listOf(memberId), calls)
        assertNull(members.findById(memberId))
        assertEquals(emptyList(), members.findCredentials(memberId))
    }

    @Test
    fun `탈퇴한 지 딱 30일이 된 회원은 아직 지우지 않는다`() {
        val memberId = withdrawnMember("kakao-1")
        clock.advance(RETENTION)

        val deleted = service.deleteExpired()

        assertEquals(0, deleted)
        assertEquals(emptyList(), calls)
        assertNotNull(members.findById(memberId))
    }

    @Test
    fun `가입한 지 오래된 활성 회원은 지우지 않는다`() {
        val memberId = members.signUpAgreed("kakao-1", NOW)
        clock.advance(RETENTION.multipliedBy(10))

        val deleted = service.deleteExpired()

        assertEquals(0, deleted)
        assertEquals(emptyList(), calls)
        assertNotNull(members.findById(memberId))
    }

    @Test
    fun `같은 카카오 계정으로 다시 가입한 새 회원은 지우지 않는다`() {
        val oldId = members.signUpAgreed("kakao-1", NOW)
        val newId = members.withdrawAndSignUpAgain(oldId, NOW)
        clock.advance(RETENTION.plusSeconds(1))

        service.deleteExpired()

        assertNull(members.findById(oldId))
        assertNotNull(members.findById(newId))
        assertEquals(newId, members.findActiveCredential(AuthProvider.KAKAO, "kakao-1")?.memberId)
    }

    @Test
    fun `데이터를 지우다 실패한 회원은 남기고 다음 회원을 이어서 지운다`() {
        val failed = withdrawnMember("kakao-1")
        val next = withdrawnMember("kakao-2")
        failingMemberId = failed
        clock.advance(RETENTION.plusSeconds(1))

        val deleted = service.deleteExpired()

        assertEquals(1, deleted)
        assertNotNull(members.findById(failed))
        assertNull(members.findById(next))
    }

    @Test
    fun `실패한 회원은 다음 실행에서 처음부터 다시 지운다`() {
        val memberId = withdrawnMember("kakao-1")
        failingMemberId = memberId
        clock.advance(RETENTION.plusSeconds(1))
        service.deleteExpired()
        failingMemberId = null
        clock.advance(Duration.ofDays(1))

        val deleted = service.deleteExpired()

        assertEquals(1, deleted)
        assertEquals(listOf(memberId, memberId), calls)
        assertNull(members.findById(memberId))
    }

    @Test
    fun `실패하면 회원 번호와 메시지를 뺀 스택을 ERROR 로 남긴다`(output: CapturedOutput) {
        val memberId = withdrawnMember("kakao-1")
        failingMemberId = memberId
        clock.advance(RETENTION.plusSeconds(1))

        service.deleteExpired()

        val line = output.out.lines().single { "탈퇴한 회원의 데이터를 지우지 못했다" in it }
        assertTrue("ERROR" in line, line)
        assertTrue(line.endsWith("탈퇴한 회원의 데이터를 지우지 못했다. 다음 실행에서 다시 지운다: memberId=$memberId"), line)
        assertTrue("java.lang.IllegalStateException" in output.out)
        assertFalse(SECRET in output.out)
        assertFalse(OVERDUE_PHRASE in output.out)
    }

    // 경보 withdrawn-member-overdue 가 이 문구를 조회한다(user-features.yaml). 문구를 바꾸면 경보도 고친다.
    @Test
    fun `탈퇴한 지 33일이 지나도 지우지 못하면 경보가 읽는 문구로 남긴다`(output: CapturedOutput) {
        val memberId = withdrawnMember("kakao-1")
        failingMemberId = memberId
        clock.advance(Duration.ofDays(33))

        service.deleteExpired()

        val line = output.out.lines().single { OVERDUE_PHRASE in it }
        assertTrue("ERROR" in line, line)
        assertTrue(line.endsWith("$OVERDUE_PHRASE: memberId=$memberId, withdrawnDays=33"), line)
    }

    // 경보 withdrawn-member-overdue 가 이 문구를 조회한다(user-features.yaml). 문구를 바꾸면 경보도 고친다.
    @Test
    fun `지울 회원 목록을 읽지 못하면 경보가 읽는 문구로 남긴다`(output: CapturedOutput) {
        val unreadable = object : MemberRepository by members {
            override fun findWithdrawnBefore(before: Instant) = error(SECRET)
        }

        val deleted = WithdrawnMemberCleanupService(unreadable, emptyList(), clock).deleteExpired()

        assertEquals(0, deleted)
        val line = output.out.lines().single { "탈퇴 회원 목록을 읽지 못해 아무도 지우지 못했다" in it }
        assertTrue("ERROR" in line, line)
        assertTrue("java.lang.IllegalStateException" in output.out)
        assertFalse(SECRET in output.out)
    }

    private fun withdrawnMember(providerUserId: String): Long {
        val memberId = members.signUpAgreed(providerUserId, NOW)
        check(members.withdraw(members.findById(memberId)!!.withdraw(NOW)))
        return memberId
    }

    companion object {
        private val NOW = Instant.parse("2026-12-12T06:00:00Z")
        private val RETENTION = Duration.ofDays(30)
        private const val SECRET = "사용자 데이터가 섞인 메시지"
        private const val OVERDUE_PHRASE = "보관 기한이 3일 지난 탈퇴 회원을 지우지 못했다"
    }
}
