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
    private val deadline = ProcessingDeadline(Duration.ofMinutes(5))
    private val agreedAt = Instant.parse("2026-12-01T00:00:00Z")
    private val requestedAt = Instant.parse("2026-12-10T03:00:00Z")

    @Test
    fun `요청하고 5분이 되면 마감을 넘긴다`() {
        val member = agreedMember(1, agreedAt)

        val over = deadline.isOver(requestedAt, member, requestedAt.plus(Duration.ofMinutes(5)))

        assertTrue(over)
    }

    @Test
    fun `요청하고 5분이 되기 전에는 마감을 넘기지 않는다`() {
        val member = agreedMember(1, agreedAt)

        val over = deadline.isOver(requestedAt, member, requestedAt.plus(Duration.ofMinutes(5)).minusMillis(1))

        assertFalse(over)
    }

    @Test
    fun `외부 AI 로 보낼 수 없는 회원은 정리가 멈춘 것이라 마감을 넘기지 않는다`() {
        val member = aiTransferWithdrawnMember(1, agreedAt)

        val over = deadline.isOver(requestedAt, member, requestedAt.plus(Duration.ofHours(1)))

        assertFalse(over)
    }

    @Test
    fun `요청한 뒤 다시 동의했으면 다시 동의한 때부터 센다`() {
        val reagreedAt = requestedAt.plus(Duration.ofMinutes(3))
        val member = aiTransferWithdrawnMember(1, agreedAt).let {
            it.copy(termsAgreements = it.termsAgreements + aiTransfer(TermsAction.AGREED, reagreedAt))
        }

        val beforeLimit = deadline.isOver(requestedAt, member, reagreedAt.plus(Duration.ofMinutes(4)))
        val afterLimit = deadline.isOver(requestedAt, member, reagreedAt.plus(Duration.ofMinutes(5)))

        assertFalse(beforeLimit)
        assertTrue(afterLimit)
    }

    @Test
    fun `회원이 없으면 마감을 넘기지 않는다`() {
        val over = deadline.isOver(requestedAt, null, requestedAt.plus(Duration.ofHours(1)))

        assertFalse(over)
    }

    @Test
    fun `마감 시간은 0 보다 길다`() {
        assertThrows<IllegalArgumentException> { ProcessingDeadline(Duration.ZERO) }
    }

    private fun aiTransfer(action: TermsAction, at: Instant) =
        TermsAgreement(TermsType.AI_TRANSFER, TermsType.AI_TRANSFER.currentVersion, action, at)
}
