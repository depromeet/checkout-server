package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.job.FakeProcessingJobRepository
import com.depromeet.checkout.core.member.FakeMemberRepository
import com.depromeet.checkout.core.member.agreedMember
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 정리 상태 카드의 `inCollection`(spec `be/api-import.md` 2절). 컬렉션(S-1 · S-2)과 같은 기준이다.
 * 이미 저장한 링크(I-1)의 [보러 가기]는 이 값이 참이면 상세로, 거짓이면 가져오기 탭 정리 상태 목록(전체)으로 간다(PRD 4-1).
 */
class ItemImportInCollectionTest {
    private val clock = FixedClock(SAVED_AT)
    private val items = FakeSavedItemRepository()
    private val members = FakeMemberRepository()
    private val jobs = FakeProcessingJobRepository { items.findById(it)?.memberId }
    private val service = itemService(items, members, jobs, clock = clock)
    private val memberId = members.save(agreedMember()).id!!

    @Test
    fun `이미 저장한 링크가 정리 전이면 컬렉션에 없다`() {
        saved(ProcessStatus.PENDING, category = null)

        val card = saveAgain()

        assertFalse(card.inCollection)
    }

    @Test
    fun `이미 저장한 링크가 정리 중이면 컬렉션에 없다`() {
        saved(ProcessStatus.PROCESSING, category = null)

        val card = saveAgain()

        assertFalse(card.inCollection)
    }

    @Test
    fun `이미 저장한 링크가 카테고리 없는 정리 실패면 컬렉션에 없다`() {
        saved(ProcessStatus.FAILED, category = null)

        val card = saveAgain()

        assertFalse(card.inCollection)
    }

    @Test
    fun `이미 저장한 링크가 카테고리가 있는 정리 완료면 컬렉션에 있다`() {
        saved(ProcessStatus.DONE, category = Category.CONTENT)

        val card = saveAgain()

        assertTrue(card.inCollection)
    }

    @Test
    fun `이미 저장한 링크가 정리가 끝난 미분류면 컬렉션에 있다`() {
        saved(ProcessStatus.DONE, category = null)

        val card = saveAgain()

        assertTrue(card.inCollection)
    }

    @Test
    fun `이미 저장한 링크가 재분류 중인 미분류면 칩이 정리 중이어도 컬렉션에 있다`() {
        val itemId = saved(ProcessStatus.DONE, category = null, memo = "메모")
        clock.advance(Duration.ofMinutes(10))
        service.writeMemo(memberId, itemId, "고친 메모")

        val card = saveAgain()

        assertEquals(ImportChip.PROCESSING, card.chip)
        assertTrue(card.inCollection)
    }

    @Test
    fun `이미 저장한 링크가 카테고리 있는 정리 실패면 칩이 정리 실패여도 컬렉션에 있다`() {
        saved(ProcessStatus.FAILED, category = Category.CONTENT)

        val card = saveAgain()

        assertEquals(ImportChip.FAILED, card.chip)
        assertTrue(card.inCollection)
    }

    @Test
    fun `이미 저장한 링크가 카테고리 있는 정리 실패를 다시 정리하는 중이어도 컬렉션에 있다`() {
        val itemId = saved(ProcessStatus.FAILED, category = Category.CONTENT)
        service.retry(memberId, itemId)

        val card = saveAgain()

        assertTrue(card.inCollection)
    }

    @Test
    fun `정리 상태 목록에 함께 보이는 정리가 끝난 미분류 카드도 컬렉션에 있다`() {
        val itemId = saved(ProcessStatus.DONE, category = null)

        val card = service.importList(memberId, ImportFilter.ALL, cursor = null, size = 50).items
            .single { it.itemId == itemId }

        assertTrue(card.inCollection)
    }

    /** [URL] 로 저장해 둔 저장물. 정리 실패는 일시적 오류로 실패한 것이다. */
    private fun saved(status: ProcessStatus, category: Category?, memo: String? = null): Long = items.put(
        savedItem(
            memberId = memberId,
            originalUrl = URL,
            memo = memo,
            memoWrittenAt = memo?.let { SAVED_AT },
            processStatus = status,
            failCode = ItemFailReason.TEMPORARY.takeIf { status == ProcessStatus.FAILED },
            category = category,
            createdAt = SAVED_AT,
        ).copy(normalizedUrlHash = SavedLink.of(URL).normalizedUrlHash),
    ).id!!

    /** [URL] 을 다시 보내 받은 이미 저장한 링크의 카드. */
    private fun saveAgain(): ImportCard {
        val result = service.save(memberId, URL, null)
        assertTrue(result.alreadySaved)
        return result.card
    }

    companion object {
        private const val URL = "https://example.com/a"
        private val SAVED_AT = Instant.parse("2026-12-12T03:00:00Z")
    }
}
