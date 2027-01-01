package com.depromeet.checkout.core.member

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.item.FakeSavedItemRepository
import com.depromeet.checkout.core.item.ProcessStatus
import com.depromeet.checkout.core.item.itemService
import com.depromeet.checkout.core.item.savedItem
import com.depromeet.checkout.core.job.FakeProcessingJobRepository
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 화면에 보여 준 약관 버전에 따라 동의를 기록하거나 기록하지 않는다(spec be/api-auth.md A-4). */
@ExtendWith(OutputCaptureExtension::class)
class MemberTermsServiceTest {
    private val members = FakeMemberRepository()
    private val items = FakeSavedItemRepository()
    private val jobs = FakeProcessingJobRepository()
    private val service = memberTermsService(members, itemService(items = items, members = members, jobs = jobs))

    @Test
    fun `옛 버전을 보고 동의하면 거절하지 않고 기록하지 않아 약관 동의가 그대로 필요하다`() {
        val memberId = signUp(Member.create("나현", null, NOW))

        service.agreeToTerms(memberId, ALL_CURRENT + (TermsType.AI_TRANSFER to PREVIOUS_VERSION))

        val info = service.myInfo(memberId)
        assertTrue(info.termsAgreementRequired)
        assertFalse(info.aiTransferAgreed)
        assertEquals(setOf(TermsType.SERVICE, TermsType.PRIVACY), agreements(memberId).map { it.type }.toSet())
    }

    @Test
    fun `서버보다 높은 버전을 보고 동의하면 약관 동의가 끝난다`() {
        val memberId = signUp(Member.create("나현", null, NOW))

        service.agreeToTerms(memberId, ALL_CURRENT + (TermsType.AI_TRANSFER to NEXT_VERSION))

        val info = service.myInfo(memberId)
        assertFalse(info.termsAgreementRequired)
        assertTrue(info.aiTransferAgreed)
    }

    @Test
    fun `철회한 회원이 옛 버전을 보고 다시 동의하면 철회한 상태 그대로이고 멈춘 정리를 이어 가지 않는다`() {
        val memberId = signUp(aiTransferWithdrawnMember())
        val before = agreements(memberId)
        items.put(savedItem(memberId = memberId, processStatus = ProcessStatus.PENDING))

        service.agreeToTerms(memberId, mapOf(TermsType.AI_TRANSFER to PREVIOUS_VERSION))

        val info = service.myInfo(memberId)
        assertFalse(info.termsAgreementRequired)
        assertFalse(info.aiTransferAgreed)
        assertEquals(before, agreements(memberId))
        assertEquals(emptyList(), jobs.all())
    }

    @Test
    fun `옛 버전을 보고 동의해도 필수 약관이 빠졌으면 거절한다`() {
        val memberId = signUp(Member.create("나현", null, NOW))

        val error = assertFailsWith<AppException> {
            service.agreeToTerms(memberId, mapOf(TermsType.AI_TRANSFER to PREVIOUS_VERSION))
        }

        assertEquals(AuthError.AUTH_REQUIRED_TERMS_NOT_AGREED, error.errorCode)
        assertEquals(emptyList(), agreements(memberId))
    }

    @Test
    fun `옛 버전이라 기록하지 않은 동의는 회원과 약관과 보여 준 버전을 로그로 남긴다`(output: CapturedOutput) {
        val memberId = signUp(Member.create("나현", null, NOW))

        service.agreeToTerms(memberId, ALL_CURRENT + (TermsType.AI_TRANSFER to PREVIOUS_VERSION))

        val logged = output.out.lines().filter { NOT_RECORDED in it }
        assertEquals(1, logged.size)
        assertTrue(logged.single().endsWith(": memberId=$memberId, type=AI_TRANSFER, shownVersion=$PREVIOUS_VERSION"))
    }

    @Test
    fun `이미 지금 버전에 동의한 회원이 옛 버전을 보고 동의하면 잃은 동의가 없어 로그를 남기지 않는다`(output: CapturedOutput) {
        val memberId = signUp(Member.create("나현", null, NOW))
        service.agreeToTerms(memberId, ALL_CURRENT)

        service.agreeToTerms(memberId, mapOf(TermsType.AI_TRANSFER to PREVIOUS_VERSION))

        assertFalse(NOT_RECORDED in output.out)
    }

    private fun signUp(member: Member): Long =
        members.signUp(member, AuthProvider.KAKAO, "kakao-1").signedUpMember().id!!

    private fun agreements(memberId: Long) = members.findById(memberId)!!.termsAgreements

    companion object {
        private val NOW = Instant.parse("2026-12-28T03:00:00Z")
        private val ALL_CURRENT = currentVersions(*TermsType.entries.toTypedArray())
        private val PREVIOUS_VERSION = TermsType.AI_TRANSFER.currentVersion - 1
        private const val NOT_RECORDED = "옛 버전의 약관을 본 동의라 기록하지 않는다"
        private val NEXT_VERSION = TermsType.AI_TRANSFER.currentVersion + 1
    }
}
