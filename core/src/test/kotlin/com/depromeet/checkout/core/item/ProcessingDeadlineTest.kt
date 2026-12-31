package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.member.TermsAction
import com.depromeet.checkout.core.member.TermsAgreement
import com.depromeet.checkout.core.member.TermsType
import com.depromeet.checkout.core.member.agreedMember
import com.depromeet.checkout.core.member.aiTransferWithdrawnMember
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Duration
import java.time.Instant
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProcessingDeadlineTest {
    private val deadline = ProcessingDeadline(LIMIT, START_LIMIT)
    private val agreedAt = Instant.parse("2026-12-01T00:00:00Z")
    private val requestedAt = Instant.parse("2026-12-10T03:00:00Z")

    @Test
    fun `정리를 시작하고 5분이 되면 마감을 넘긴다`() {
        val member = agreedMember(1, agreedAt)
        val startedAt = requestedAt.plus(Duration.ofMinutes(20))

        assertFalse(deadline.isOver(requestedAt, startedAt, member, startedAt.plus(LIMIT).minusMillis(1)))
        assertTrue(deadline.isOver(requestedAt, startedAt, member, startedAt.plus(LIMIT)))
    }

    @Test
    fun `시작하기 전에는 요청하고 1시간이 되어야 마감을 넘긴다`() {
        val member = agreedMember(1, agreedAt)

        assertFalse(deadline.isOver(requestedAt, null, member, requestedAt.plus(START_LIMIT).minusMillis(1)))
        assertTrue(deadline.isOver(requestedAt, null, member, requestedAt.plus(START_LIMIT)))
    }

    @Test
    fun `외부 AI 로 보낼 수 없는 회원은 정리가 멈춘 것이라 마감을 넘기지 않는다`() {
        val member = aiTransferWithdrawnMember(1, agreedAt)
        val later = requestedAt.plus(Duration.ofDays(1))

        assertFalse(deadline.isOver(requestedAt, null, member, later))
        assertFalse(deadline.isOver(requestedAt, requestedAt, member, later))
    }

    @Test
    fun `다시 동의했으면 5분도 1시간도 다시 동의한 때부터 센다`() {
        val reagreedAt = requestedAt.plus(Duration.ofMinutes(3))
        val member = aiTransferWithdrawnMember(1, agreedAt).let {
            it.copy(termsAgreements = it.termsAgreements + aiTransfer(TermsAction.AGREED, reagreedAt))
        }

        assertFalse(deadline.isOver(requestedAt, requestedAt, member, reagreedAt.plus(LIMIT).minusMillis(1)))
        assertTrue(deadline.isOver(requestedAt, requestedAt, member, reagreedAt.plus(LIMIT)))
        assertFalse(deadline.isOver(requestedAt, null, member, reagreedAt.plus(START_LIMIT).minusMillis(1)))
        assertTrue(deadline.isOver(requestedAt, null, member, reagreedAt.plus(START_LIMIT)))
    }

    @Test
    fun `회원이 없으면 마감을 넘기지 않는다`() {
        assertFalse(deadline.isOver(requestedAt, null, null, requestedAt.plus(Duration.ofDays(1))))
    }

    @Test
    fun `마감 시간은 0 보다 길다`() {
        assertThrows<IllegalArgumentException> { ProcessingDeadline(Duration.ZERO, START_LIMIT) }
        assertThrows<IllegalArgumentException> { ProcessingDeadline(LIMIT, Duration.ZERO) }
    }

    private fun aiTransfer(action: TermsAction, at: Instant) =
        TermsAgreement(TermsType.AI_TRANSFER, TermsType.AI_TRANSFER.currentVersion, action, at)

    companion object {
        private val LIMIT = Duration.ofMinutes(5)
        private val START_LIMIT = Duration.ofHours(1)
    }
}
