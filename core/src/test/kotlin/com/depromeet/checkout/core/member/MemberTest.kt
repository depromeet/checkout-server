package com.depromeet.checkout.core.member

import com.depromeet.checkout.core.common.error.AppException
import org.junit.jupiter.api.Test
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MemberTest {
    @Test
    fun `새 회원은 활성 상태다`() {
        assertEquals(MemberStatus.ACTIVE, Member.create("나현", null, NOW).status)
    }

    @Test
    fun `닉네임이 비어 있거나 30자를 넘으면 만들 수 없다`() {
        assertFailsWith<IllegalArgumentException> { Member.create(" ", null, NOW) }
        assertFailsWith<IllegalArgumentException> { Member.create("가".repeat(31), null, NOW) }
    }

    @Test
    fun `탈퇴 시각 없이 탈퇴 상태일 수 없다`() {
        assertFailsWith<IllegalArgumentException> {
            Member.create("나현", null, NOW).copy(status = MemberStatus.WITHDRAWN)
        }
    }

    @Test
    fun `새 회원은 동의한 약관이 없다`() {
        val member = Member.create("나현", null, NOW)

        assertEquals(emptyList(), member.termsAgreements)
        assertEquals(TermsType.entries.toSet(), member.missingRequiredTerms())
    }

    @Test
    fun `약관에 동의하면 지금 버전의 동의 기록을 만든다`() {
        val member = Member.create("나현", null, NOW)

        val added = member.newTermsAgreements(currentVersions(TermsType.SERVICE, TermsType.PRIVACY), LATER)

        assertEquals(
            setOf(agreed(TermsType.SERVICE, LATER), agreed(TermsType.PRIVACY, LATER)),
            added.toSet(),
        )
    }

    @Test
    fun `이미 동의한 상태인 약관은 다시 기록하지 않는다`() {
        val member = Member.create("나현", null, NOW).copy(termsAgreements = listOf(agreed(TermsType.SERVICE, NOW)))

        val added = member.newTermsAgreements(currentVersions(TermsType.SERVICE), LATER)

        assertEquals(emptyList(), added)
    }

    @Test
    fun `동의 철회 다시 동의를 쌓으면 마지막 기록으로 동의 상태를 판단한다`() {
        val agreedOnce = requiredAgreed(NOW)
        val withdrawn = agreedOnce + withdrawn(TermsType.SERVICE, LATER)
        val agreedAgain = withdrawn + agreed(TermsType.SERVICE, LATER.plusSeconds(60))
        val member = Member.create("나현", null, NOW)

        assertEquals(emptySet(), member.copy(termsAgreements = agreedOnce).missingRequiredTerms())
        assertEquals(setOf(TermsType.SERVICE), member.copy(termsAgreements = withdrawn).missingRequiredTerms())
        assertEquals(emptySet(), member.copy(termsAgreements = agreedAgain).missingRequiredTerms())
    }

    @Test
    fun `철회한 약관에 다시 동의하면 동의 기록을 만든다`() {
        val member = Member.create("나현", null, NOW)
            .copy(termsAgreements = listOf(agreed(TermsType.SERVICE, NOW), withdrawn(TermsType.SERVICE, LATER)))

        val added = member.newTermsAgreements(currentVersions(TermsType.SERVICE), LATER)

        assertEquals(listOf(agreed(TermsType.SERVICE, LATER)), added)
    }

    @Test
    fun `예전 버전에만 동의한 약관은 다시 동의해야 한다`() {
        val old = TermsAgreement(TermsType.SERVICE, 0, TermsAction.AGREED, NOW)
        val member = Member.create("나현", null, NOW).copy(termsAgreements = listOf(old))

        val added = member.newTermsAgreements(currentVersions(TermsType.SERVICE), LATER)

        assertEquals(TermsType.entries.toSet(), member.missingRequiredTerms())
        assertEquals(listOf(agreed(TermsType.SERVICE, LATER)), added)
    }

    @Test
    fun `필수 약관에 모두 동의한 회원은 외부 AI 로 보낼 수 있다`() {
        val member = Member.create("나현", null, NOW).copy(termsAgreements = requiredAgreed(NOW))

        assertTrue(member.isAiTransferAllowed())
    }

    @Test
    fun `필수 약관 동의가 남은 회원은 외부 AI 로 보낼 수 없다`() {
        val member = Member.create("나현", null, NOW).copy(termsAgreements = listOf(agreed(TermsType.SERVICE, NOW)))

        assertFalse(member.isAiTransferAllowed())
    }

    @Test
    fun `외부 AI 전송 동의를 철회한 회원은 외부 AI 로 보낼 수 없다`() {
        val member = Member.create("나현", null, NOW).copy(
            termsAgreements = requiredAgreed(NOW) + withdrawn(TermsType.AI_TRANSFER, LATER),
        )

        assertFalse(member.isAiTransferAllowed())
    }

    @Test
    fun `외부 AI 전송 동의 기록이 없는 회원은 가입이 끝나지 않았고 외부 AI 로 보낼 수 없다`() {
        val member = Member.create("나현", null, NOW).copy(termsAgreements = otherRequiredAgreed(NOW))

        assertEquals(setOf(TermsType.AI_TRANSFER), member.missingRequiredTerms())
        assertFalse(member.aiTransferAgreed())
        assertFalse(member.isAiTransferAllowed())
    }

    @Test
    fun `외부 AI 로 보낼 수 없는 이유는 상태에 따라 하나로 정해지고 보낼 수 있으면 없다`() {
        val base = Member.create("나현", null, NOW)
        val cases = mapOf(
            base.copy(termsAgreements = requiredAgreed(NOW)) to null,
            base.copy(termsAgreements = otherRequiredAgreed(NOW)) to AiTransferRefusalReason.REQUIRED_TERMS_MISSING,
            base.copy(termsAgreements = requiredAgreed(NOW) + withdrawn(TermsType.AI_TRANSFER, LATER)) to
                AiTransferRefusalReason.AI_TRANSFER_WITHDRAWN,
            base.copy(termsAgreements = requiredAgreed(NOW)).withdraw(LATER) to
                AiTransferRefusalReason.MEMBER_NOT_ACTIVE,
        )

        for ((member, reason) in cases) {
            assertEquals(reason, member.aiTransferRefusalReason(), member.termsAgreements.toString())
            assertEquals(reason == null, member.isAiTransferAllowed())
        }
    }

    @Test
    fun `외부 AI 전송 동의를 철회한 회원의 거절 상세는 남은 약관이 비어 있어도 철회가 이유라고 남긴다`() {
        val member = Member.create("나현", null, NOW).copy(
            id = 7,
            termsAgreements = requiredAgreed(NOW) + withdrawn(TermsType.AI_TRANSFER, LATER),
        )

        val error = assertFailsWith<AppException> { member.requireAiTransferAllowed() }

        assertEquals(AuthError.AUTH_TERMS_AGREEMENT_REQUIRED, error.errorCode)
        assertEquals("외부 AI 로 보낼 수 없는 회원이다: memberId=7, reason=AI_TRANSFER_WITHDRAWN, missing=", error.detail)
    }

    @Test
    fun `필수 약관 동의가 남은 회원의 거절 상세는 이유와 남은 약관을 남긴다`() {
        val member = Member.create("나현", null, NOW).copy(id = 7, termsAgreements = otherRequiredAgreed(NOW))

        val error = assertFailsWith<AppException> { member.requireAiTransferAllowed() }

        assertEquals(
            "외부 AI 로 보낼 수 없는 회원이다: memberId=7, reason=REQUIRED_TERMS_MISSING, missing=AI_TRANSFER",
            error.detail,
        )
    }

    @Test
    fun `거절 상세는 남은 약관이 여럿이면 공백 없는 쉼표로 이어 키 사이 구분과 겹치지 않는다`() {
        val member = Member.create("나현", null, NOW).copy(id = 7)

        val error = assertFailsWith<AppException> { member.requireAiTransferAllowed() }

        assertEquals(
            "외부 AI 로 보낼 수 없는 회원이다: memberId=7, reason=REQUIRED_TERMS_MISSING, missing=SERVICE,PRIVACY,AI_TRANSFER",
            error.detail,
        )
    }

    @Test
    fun `외부 AI 로 보낼 수 있는 회원은 거절하지 않는다`() {
        Member.create("나현", null, NOW).copy(termsAgreements = requiredAgreed(NOW)).requireAiTransferAllowed()
    }

    @Test
    fun `외부 AI 전송 동의를 철회한 회원은 가입이 끝난 회원이다`() {
        val member = Member.create("나현", null, NOW).copy(
            termsAgreements = requiredAgreed(NOW) + withdrawn(TermsType.AI_TRANSFER, LATER),
        )

        assertEquals(emptySet(), member.missingRequiredTerms())
        assertFalse(member.aiTransferAgreed())
    }

    @Test
    fun `동의한 적 없이 철회 기록만 있는 회원은 가입이 끝나지 않았다`() {
        val member = Member.create("나현", null, NOW).copy(
            termsAgreements = otherRequiredAgreed(NOW) + withdrawn(TermsType.AI_TRANSFER, LATER),
        )

        assertEquals(setOf(TermsType.AI_TRANSFER), member.missingRequiredTerms())
        assertFalse(member.isAiTransferAllowed())
    }

    @Test
    fun `예전 버전에서 철회한 회원은 버전이 올라도 가입이 끝난 회원이고 다시 동의하면 지금 버전으로 기록한다`() {
        val member = Member.create("나현", null, NOW).copy(
            termsAgreements = otherRequiredAgreed(NOW) +
                TermsAgreement(TermsType.AI_TRANSFER, 0, TermsAction.AGREED, NOW) +
                TermsAgreement(TermsType.AI_TRANSFER, 0, TermsAction.WITHDRAWN, LATER),
        )

        val added = member.newTermsAgreements(currentVersions(TermsType.AI_TRANSFER), LATER.plusSeconds(60))

        assertEquals(emptySet(), member.missingRequiredTerms())
        assertFalse(member.isAiTransferAllowed())
        assertEquals(listOf(agreed(TermsType.AI_TRANSFER, LATER.plusSeconds(60))), added)
        assertTrue(member.copy(termsAgreements = member.termsAgreements + added).isAiTransferAllowed())
    }

    @Test
    fun `예전 버전의 외부 AI 전송에만 동의한 회원은 다시 동의해야 하고 그 전에는 보낼 수 없다`() {
        val member = Member.create("나현", null, NOW).copy(
            termsAgreements = otherRequiredAgreed(NOW) +
                TermsAgreement(TermsType.AI_TRANSFER, 0, TermsAction.AGREED, NOW),
        )

        assertEquals(setOf(TermsType.AI_TRANSFER), member.missingRequiredTerms())
        assertFalse(member.aiTransferAgreed())
        assertFalse(member.isAiTransferAllowed())
        assertNull(member.termsAgreementStatuses().single { it.type == TermsType.AI_TRANSFER }.agreedAt)
    }

    @Test
    fun `외부 AI 전송 동의 기록이 없던 때부터는 동의를 유지한 것이 아니다`() {
        val member = Member.create("나현", null, NOW).copy(
            termsAgreements = otherRequiredAgreed(NOW) + agreed(TermsType.AI_TRANSFER, LATER),
        )

        assertFalse(member.keptAiTransferConsent(NOW, LATER.plusSeconds(60)))
        assertTrue(member.keptAiTransferConsent(LATER, LATER.plusSeconds(60)))
    }

    @Test
    fun `외부 AI 전송 동의를 철회했다가 다시 동의하면 외부 AI 로 보낼 수 있다`() {
        val member = Member.create("나현", null, NOW).copy(
            termsAgreements = requiredAgreed(NOW) + withdrawn(TermsType.AI_TRANSFER, LATER) +
                agreed(TermsType.AI_TRANSFER, LATER.plusSeconds(60)),
        )

        assertTrue(member.isAiTransferAllowed())
    }

    @Test
    fun `탈퇴하면 탈퇴 상태와 탈퇴 시각을 가진 회원을 돌려준다`() {
        val member = Member.create("나현", null, NOW)

        val withdrawn = member.withdraw(LATER)

        assertEquals(MemberStatus.WITHDRAWN, withdrawn.status)
        assertEquals(LATER, withdrawn.withdrawnAt)
        assertEquals(LATER, withdrawn.updatedAt)
    }

    @Test
    fun `이미 탈퇴한 회원은 다시 탈퇴할 수 없다`() {
        val withdrawn = Member.create("나현", null, NOW).withdraw(LATER)

        assertFailsWith<IllegalStateException> { withdrawn.withdraw(LATER) }
    }

    @Test
    fun `탈퇴한 회원은 외부 AI 로 보낼 수 없다`() {
        val member = Member.create("나현", null, NOW)
            .copy(termsAgreements = requiredAgreed(NOW), status = MemberStatus.WITHDRAWN, withdrawnAt = LATER)

        assertFalse(member.isAiTransferAllowed())
    }

    @Test
    fun `외부 AI 전송 동의를 철회하면 지금 버전의 철회 기록을 만든다`() {
        val member = Member.create("나현", null, NOW).copy(termsAgreements = listOf(agreed(TermsType.AI_TRANSFER, NOW)))

        assertEquals(withdrawn(TermsType.AI_TRANSFER, LATER), member.newTermsWithdrawal(TermsType.AI_TRANSFER, LATER))
    }

    @Test
    fun `외부 AI 전송에 동의한 적 없는 회원이 철회하면 철회 기록을 만들지 않는다`() {
        val member = Member.create("나현", null, NOW)

        assertNull(member.newTermsWithdrawal(TermsType.AI_TRANSFER, LATER))
    }

    @Test
    fun `이미 철회한 상태면 철회 기록을 다시 만들지 않는다`() {
        val member = Member.create("나현", null, NOW)
            .copy(termsAgreements = listOf(agreed(TermsType.AI_TRANSFER, NOW), withdrawn(TermsType.AI_TRANSFER, LATER)))

        assertNull(member.newTermsWithdrawal(TermsType.AI_TRANSFER, LATER.plusSeconds(60)))
    }

    @Test
    fun `철회할 수 없는 약관은 철회 기록을 만들 수 없다`() {
        val member = Member.create("나현", null, NOW).copy(termsAgreements = requiredAgreed(NOW))

        assertFailsWith<IllegalArgumentException> { member.newTermsWithdrawal(TermsType.SERVICE, LATER) }
    }

    @Test
    fun `약관 동의 상태는 종류마다 지금 버전의 동의 여부와 마지막 동의 시각을 준다`() {
        val member = Member.create("나현", null, NOW).copy(
            termsAgreements = listOf(
                agreed(TermsType.SERVICE, NOW),
                agreed(TermsType.AI_TRANSFER, NOW),
                withdrawn(TermsType.AI_TRANSFER, LATER),
            ),
        )

        val statuses = member.termsAgreementStatuses().associateBy { it.type }

        assertEquals(
            TermsAgreementStatus(TermsType.SERVICE, true, TermsType.SERVICE.currentVersion, true, NOW),
            statuses[TermsType.SERVICE],
        )
        assertEquals(
            TermsAgreementStatus(TermsType.PRIVACY, true, TermsType.PRIVACY.currentVersion, false, null),
            statuses[TermsType.PRIVACY],
        )
        assertEquals(
            TermsAgreementStatus(TermsType.AI_TRANSFER, true, TermsType.AI_TRANSFER.currentVersion, false, NOW),
            statuses[TermsType.AI_TRANSFER],
        )
    }

    @Test
    fun `외부 AI 전송 동의 기록이 없으면 동의하지 않은 상태이고 동의 시각은 없다`() {
        val member = Member.create("나현", null, NOW).copy(termsAgreements = otherRequiredAgreed(NOW))

        val status = member.termsAgreementStatuses().single { it.type == TermsType.AI_TRANSFER }

        assertEquals(
            TermsAgreementStatus(TermsType.AI_TRANSFER, true, TermsType.AI_TRANSFER.currentVersion, false, null),
            status,
        )
    }

    @Test
    fun `외부 AI 전송 동의의 마지막 기록이 동의면 동의한 상태다`() {
        val member = Member.create("나현", null, NOW).copy(
            termsAgreements = listOf(
                agreed(TermsType.AI_TRANSFER, NOW),
                withdrawn(TermsType.AI_TRANSFER, LATER),
                agreed(TermsType.AI_TRANSFER, LATER.plusSeconds(60)),
            ),
        )

        assertTrue(member.aiTransferAgreed())
    }

    @Test
    fun `외부 AI 전송 동의의 마지막 기록이 철회면 동의하지 않은 상태다`() {
        val member = Member.create("나현", null, NOW)
            .copy(termsAgreements = listOf(agreed(TermsType.AI_TRANSFER, NOW), withdrawn(TermsType.AI_TRANSFER, LATER)))

        assertFalse(member.aiTransferAgreed())
    }

    @Test
    fun `지금 버전보다 높은 버전의 외부 AI 전송에 동의한 회원은 동의한 상태이고 외부 AI 로 보낼 수 있다`() {
        val member = Member.create("나현", null, NOW).copy(
            termsAgreements = otherRequiredAgreed(NOW) + aiTransfer(NEXT_VERSION, TermsAction.AGREED, NOW),
        )

        val status = member.termsAgreementStatuses().single { it.type == TermsType.AI_TRANSFER }

        assertTrue(member.isAiTransferAllowed())
        assertEquals(
            TermsAgreementStatus(TermsType.AI_TRANSFER, true, TermsType.AI_TRANSFER.currentVersion, true, NOW),
            status,
        )
    }

    /** 철회 기록에는 철회할 때의 지금 버전이 남아, 버전을 올리기 전에 새 버전에 동의했으면 철회 기록의 버전이 더 낮다. */
    @Test
    fun `버전을 올리기 전에 새 버전에 동의했다가 철회한 회원은 버전을 올린 뒤에도 철회한 상태다`() {
        val member = Member.create("나현", null, NOW).copy(
            termsAgreements = otherRequiredAgreed(NOW) +
                aiTransfer(TermsType.AI_TRANSFER.currentVersion, TermsAction.AGREED, NOW) +
                aiTransfer(PREVIOUS_VERSION, TermsAction.WITHDRAWN, LATER),
        )

        val status = member.termsAgreementStatuses().single { it.type == TermsType.AI_TRANSFER }

        assertEquals(AiTransferRefusalReason.AI_TRANSFER_WITHDRAWN, member.aiTransferRefusalReason())
        assertEquals(emptySet(), member.missingRequiredTerms())
        assertEquals(
            TermsAgreementStatus(TermsType.AI_TRANSFER, true, TermsType.AI_TRANSFER.currentVersion, false, NOW),
            status,
        )
    }

    @Test
    fun `지금 버전보다 높은 버전을 보고 동의하면 그 버전으로 기록한다`() {
        val member = Member.create("나현", null, NOW)

        val added = member.newTermsAgreements(mapOf(TermsType.AI_TRANSFER to NEXT_VERSION), LATER)

        assertEquals(listOf(aiTransfer(NEXT_VERSION, TermsAction.AGREED, LATER)), added)
    }

    @Test
    fun `지금 버전보다 옛 버전을 보고 동의하면 기록하지 않는다`() {
        val member = Member.create("나현", null, NOW)

        val added = member.newTermsAgreements(mapOf(TermsType.AI_TRANSFER to PREVIOUS_VERSION), LATER)

        assertEquals(emptyList(), added)
    }

    @Test
    fun `지금 버전에 동의한 회원이 더 높은 버전을 보고 동의하면 그 버전을 더 기록한다`() {
        val member = Member.create("나현", null, NOW).copy(termsAgreements = requiredAgreed(NOW))

        val added = member.newTermsAgreements(mapOf(TermsType.AI_TRANSFER to NEXT_VERSION), LATER)

        assertEquals(listOf(aiTransfer(NEXT_VERSION, TermsAction.AGREED, LATER)), added)
    }

    @Test
    fun `더 높은 버전에 동의한 회원이 지금 버전을 보고 동의하면 다시 기록하지 않는다`() {
        val member = Member.create("나현", null, NOW)
            .copy(termsAgreements = listOf(aiTransfer(NEXT_VERSION, TermsAction.AGREED, NOW)))

        val added = member.newTermsAgreements(currentVersions(TermsType.AI_TRANSFER), LATER)

        assertEquals(emptyList(), added)
    }

    private fun aiTransfer(version: Int, action: TermsAction, at: Instant) =
        TermsAgreement(TermsType.AI_TRANSFER, version, action, at)

    private fun requiredAgreed(at: Instant) = TermsType.entries.filter { it.required }.map { agreed(it, at) }

    /** 외부 AI 전송을 뺀 필수 약관에 동의한 기록. */
    private fun otherRequiredAgreed(at: Instant) = requiredAgreed(at).filter { it.type != TermsType.AI_TRANSFER }

    private fun agreed(type: TermsType, at: Instant) = TermsAgreement(type, type.currentVersion, TermsAction.AGREED, at)

    private fun withdrawn(type: TermsType, at: Instant) =
        TermsAgreement(type, type.currentVersion, TermsAction.WITHDRAWN, at)

    companion object {
        private val NOW = Instant.parse("2026-11-21T03:00:00Z")
        private val LATER = NOW.plusSeconds(60)
        private val PREVIOUS_VERSION = TermsType.AI_TRANSFER.currentVersion - 1
        private val NEXT_VERSION = TermsType.AI_TRANSFER.currentVersion + 1
    }
}
