package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.job.FakeProcessingJobRepository
import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.member.AuthError
import com.depromeet.checkout.core.member.FakeMemberRepository
import com.depromeet.checkout.core.member.agreedMember
import com.depromeet.checkout.core.member.aiTransferWithdrawnMember
import org.junit.jupiter.api.Test
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 없어진 재분류 요청(S-9)과, 분류 중인 저장물의 정리 상태 카드. */
class ItemReclassifyTest {
    private val items = FakeSavedItemRepository()
    private val members = FakeMemberRepository()
    private val jobs = FakeProcessingJobRepository { items.findById(it)?.memberId }
    private val service = itemService(items, members, jobs, clock = FixedClock(NOW))
    private val memberId = members.save(agreedMember()).id!!

    @Test
    fun `재분류 요청은 어떤 저장물이든 409 이고 작업을 만들지 않는다`() {
        val itemIds = listOf(
            savedItem(memberId = memberId, category = null, memo = "메모", memoWrittenAt = SAVED_AT),
            savedItem(memberId = memberId, category = Category.ETC, memo = "메모", memoWrittenAt = SAVED_AT),
            savedItem(memberId = memberId, category = Category.PLACE),
            savedItem(memberId = memberId, processStatus = ProcessStatus.PENDING, category = null),
        ).map { items.put(it).id!! }

        itemIds.forEach {
            val error = assertFailsWith<AppException> { service.reclassify(memberId, it) }
            assertEquals(ItemError.ITEM_RECLASSIFY_NOT_ALLOWED, error.errorCode)
        }
        assertTrue(jobs.all().isEmpty())
    }

    @Test
    fun `재분류 요청도 외부 AI 전송 동의를 철회한 회원은 저장물이 없어도 403 이다`() {
        val withdrawn = members.save(aiTransferWithdrawnMember()).id!!

        val error = assertFailsWith<AppException> { service.reclassify(withdrawn, 999) }

        assertEquals(AuthError.AUTH_TERMS_AGREEMENT_REQUIRED, error.errorCode)
    }

    @Test
    fun `재분류 요청도 없거나 다른 회원의 것이거나 지운 저장물은 404 다`() {
        val others = items.put(savedItem(memberId = memberId + 100, category = null)).id!!
        val deleted = items.put(savedItem(memberId = memberId, category = null, deletedAt = NOW)).id!!

        listOf(999, others, deleted).forEach {
            val error = assertFailsWith<AppException> { service.reclassify(memberId, it) }
            assertEquals(ItemError.ITEM_NOT_FOUND, error.errorCode)
        }
    }

    @Test
    fun `앞 릴리스가 넣은 재분류가 남아 있으면 분류 중 카드이고 요청한 시각부터 센다`() {
        val itemId = unclassified()
        reclassifying(itemId)

        val card = unclassifiedCard()

        assertEquals(ImportChip.PROCESSING, card.chip)
        assertTrue(card.reclassifying)
        assertEquals(NOW, card.requestedAt)
        assertEquals(SAVED_AT, card.savedAt)
        assertEquals(card, service.importStatus(memberId, listOf(itemId)).items.single())
        assertEquals(ItemReclassifyState.IN_PROGRESS, service.detail(memberId, itemId).reclassify)
    }

    @Test
    fun `앞 릴리스가 넣은 재분류 중에 쓴 메모는 저장만 하고 분류하지 않는다`() {
        val itemId = unclassified()
        reclassifying(itemId)

        val result = service.writeMemo(memberId, itemId, "고친 메모")

        assertEquals(ItemMemoResult("고친 메모", MemoClassification.NONE), result)
        assertEquals(JobReason.CATEGORY_CHANGED, jobs.findLatestAnalyze(itemId)!!.reason)
    }

    @Test
    fun `분류 중이 아닌 미분류 저장물의 정리 상태 카드는 칩이 없고 저장한 시각부터 센다`() {
        unclassified()

        val card = unclassifiedCard()

        assertNull(card.chip)
        assertFalse(card.reclassifying)
        assertEquals(SAVED_AT, card.requestedAt)
    }

    @Test
    fun `분류 중에 카테고리를 직접 고르면 정리 상태 카드도 분류 중이 아니다`() {
        val itemId = service.save(memberId, "https://example.com/chosen", null).card.itemId
        jobs.all().forEach { jobs.failUnfinished(it.id!!, "TEST", null, NOW) }
        items.updateProcessStatus(itemId, ProcessStatus.DONE, null, NOW)
        service.writeMemo(memberId, itemId, "메모")
        service.chooseCategory(memberId, itemId, Category.PLACE)

        val card = service.save(memberId, "https://example.com/chosen", null).card

        assertFalse(card.reclassifying)
        assertNull(card.chip)
        assertEquals(ItemReclassifyState.HIDDEN, service.detail(memberId, itemId).reclassify)
    }

    private fun unclassifiedCard(): ImportCard =
        service.importList(memberId, ImportFilter.UNCLASSIFIED, cursor = null, size = 10).items.single()

    private fun reclassifying(itemId: Long) {
        jobs.create(ProcessingJob.create(itemId, JobType.ANALYZE, JobReason.CATEGORY_CHANGED, NOW))
    }

    private fun unclassified(): Long = items.put(
        savedItem(memberId = memberId, category = null, memo = "메모", memoWrittenAt = SAVED_AT, createdAt = SAVED_AT),
    ).id!!

    companion object {
        private val NOW = Instant.parse("2026-12-12T03:00:00Z")
        private val SAVED_AT = Instant.parse("2026-12-01T00:00:00Z")
    }
}
