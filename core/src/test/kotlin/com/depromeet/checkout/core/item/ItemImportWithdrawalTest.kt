package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.job.FakeJobQueue
import com.depromeet.checkout.core.job.FakeProcessingJobRepository
import com.depromeet.checkout.core.member.FakeMemberRepository
import com.depromeet.checkout.core.member.TermsAction
import com.depromeet.checkout.core.member.TermsAgreement
import com.depromeet.checkout.core.member.TermsType
import com.depromeet.checkout.core.member.agreedMember
import org.junit.jupiter.api.Test
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

/**
 * 외부 AI 전송 동의를 철회한 회원의 정리 상태 카드(spec `be/api-import.md` 2절 `chip`, PRD COMMON-03).
 * 정리 전 · 정리 중은 정리 전으로 보이고, 재분류 중은 분류 중으로 보이지 않는다.
 */
class ItemImportWithdrawalTest {
    private val items = FakeSavedItemRepository()
    private val members = FakeMemberRepository()
    private val jobs = FakeProcessingJobRepository { items.findById(it)?.memberId }
    private val service = itemService(items, members, jobs, FakeJobQueue(), clock = FixedClock(NOW))
    private val memberId = members.save(agreedMember()).id!!

    @Test
    fun `철회한 회원의 정리 중 저장물은 정리 상태 목록에서 정리 전 칩이다`() {
        put(ProcessStatus.PROCESSING)
        withdraw()

        val card = service.importList(memberId, ImportFilter.ALL, cursor = null, size = 10).items.single()

        assertEquals(ImportChip.PENDING, card.chip)
    }

    @Test
    fun `철회한 회원의 정리 중 저장물은 정리 상태 확인에서도 정리 전 칩이다`() {
        val itemId = put(ProcessStatus.PROCESSING)
        withdraw()

        val card = service.importStatus(memberId, listOf(itemId)).items.single()

        assertEquals(ImportChip.PENDING, card.chip)
    }

    @Test
    fun `철회한 회원의 정리 전 저장물은 정리 전 칩 그대로다`() {
        put(ProcessStatus.PENDING)
        withdraw()

        val card = service.importList(memberId, ImportFilter.ALL, cursor = null, size = 10).items.single()

        assertEquals(ImportChip.PENDING, card.chip)
    }

    @Test
    fun `철회한 회원의 정리 실패 저장물은 정리 실패 칩과 실패 이유 그대로다`() {
        put(ProcessStatus.FAILED, failCode = ItemFailReason.ACCESS_DENIED)
        withdraw()

        val card = service.importList(memberId, ImportFilter.ALL, cursor = null, size = 10).items.single()

        assertEquals(ImportChip.FAILED, card.chip)
        assertEquals(ItemFailReason.ACCESS_DENIED, card.failReason)
    }

    @Test
    fun `철회한 회원의 재분류 중 저장물은 분류 중이 아니고 미분류 목록에 그대로 있다`() {
        val itemId = put(ProcessStatus.DONE)
        service.writeMemo(memberId, itemId, "고친 메모")
        withdraw()

        val card = service.importList(memberId, ImportFilter.UNCLASSIFIED, cursor = null, size = 10).items.single()

        assertEquals(itemId, card.itemId)
        assertNull(card.chip)
        assertFalse(card.reclassifying)
    }

    @Test
    fun `동의한 회원의 정리 중 저장물은 정리 중 칩이다`() {
        put(ProcessStatus.PROCESSING)

        val card = service.importList(memberId, ImportFilter.ALL, cursor = null, size = 10).items.single()

        assertEquals(ImportChip.PROCESSING, card.chip)
    }

    private fun put(status: ProcessStatus, failCode: ItemFailReason? = null): Long = items.put(
        savedItem(
            memberId = memberId,
            processStatus = status,
            failCode = failCode,
            category = null,
            memo = "메모",
            memoWrittenAt = NOW,
        ),
    ).id!!

    private fun withdraw() {
        members.appendTermsAgreements(
            memberId,
            listOf(
                TermsAgreement(TermsType.AI_TRANSFER, TermsType.AI_TRANSFER.currentVersion, TermsAction.WITHDRAWN, NOW),
            ),
            NOW,
        )
    }

    companion object {
        private val NOW = Instant.parse("2026-12-12T03:00:00Z")
    }
}
