package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.link.CollectLevel
import org.junit.jupiter.api.Test
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ItemScreenStatesTest {
    @Test
    fun `제목과 썸네일이 있으면 A 카드다`() {
        assertEquals(ItemCardType.A, ItemCardType.of(title = "제목", thumbnailUrl = "https://img.example.com/1.png"))
    }

    @Test
    fun `제목만 있으면 B 카드다`() {
        assertEquals(ItemCardType.B, ItemCardType.of(title = "제목", thumbnailUrl = null))
    }

    @Test
    fun `제목이 없으면 썸네일이 있어도 C 카드다`() {
        assertEquals(ItemCardType.C, ItemCardType.of(title = null, thumbnailUrl = "https://img.example.com/1.png"))
    }

    @Test
    fun `빈 제목은 제목이 없는 것으로 본다`() {
        assertEquals(ItemCardType.C, ItemCardType.of(title = "  ", thumbnailUrl = null))
    }

    @Test
    fun `정리가 끝난 링크만 저장물은 링크만이다`() {
        assertTrue(isLinkOnly(ProcessStatus.DONE, CollectLevel.LINK_MEMO))
    }

    @Test
    fun `정리 실패한 링크만 저장물은 링크만이 아니다`() {
        assertFalse(isLinkOnly(ProcessStatus.FAILED, CollectLevel.LINK_MEMO))
    }

    @Test
    fun `내용을 받은 저장물은 제목이 없어도 링크만이 아니다`() {
        assertFalse(isLinkOnly(ProcessStatus.DONE, CollectLevel.AUTO))
    }

    @Test
    fun `정리 실패가 아니면 다시 정리 버튼이 없다`() {
        assertEquals(ItemRetryState.HIDDEN, retryState(failReason = null))
    }

    @Test
    fun `원문 접근 제한이면 한도가 남아도 다시 정리 버튼이 없다`() {
        assertEquals(ItemRetryState.HIDDEN, retryState(ItemFailReason.ACCESS_DENIED))
        assertEquals(ItemRetryState.HIDDEN, retryState(ItemFailReason.ACCESS_DENIED, limitReached = true))
    }

    @Test
    fun `일시적 오류는 다시 정리할 수 있다`() {
        assertEquals(ItemRetryState.AVAILABLE, retryState(ItemFailReason.TEMPORARY))
    }

    @Test
    fun `정리 한도로 실패한 날에는 다음 날을 기다린다`() {
        assertEquals(ItemRetryState.WAIT_NEXT_DAY, retryState(ItemFailReason.DAILY_LIMIT, failedToday = true))
    }

    @Test
    fun `정리 한도로 실패하고 날이 지났으면 다시 정리할 수 있다`() {
        assertEquals(ItemRetryState.AVAILABLE, retryState(ItemFailReason.DAILY_LIMIT, failedToday = false))
    }

    @Test
    fun `오늘 다시 정리를 다 썼으면 누를 수 없다`() {
        assertEquals(ItemRetryState.LIMIT_REACHED, retryState(ItemFailReason.TEMPORARY, limitReached = true))
    }

    @Test
    fun `정리 한도로 실패한 날이면 오늘 다시 정리를 다 써도 다음 날을 기다린다`() {
        assertEquals(
            ItemRetryState.WAIT_NEXT_DAY,
            retryState(ItemFailReason.DAILY_LIMIT, failedToday = true, limitReached = true),
        )
    }

    @Test
    fun `일시적 오류는 실패한 날과 관계없다`() {
        assertEquals(ItemRetryState.AVAILABLE, retryState(ItemFailReason.TEMPORARY, failedToday = true))
    }

    @Test
    fun `카테고리가 있는 정리 실패 저장물을 다시 정리하는 중이면 버튼이 로딩이고 다른 상태보다 먼저다`() {
        assertEquals(ItemRetryState.IN_PROGRESS, retryState(ItemFailReason.TEMPORARY, inProgress = true))
        assertEquals(
            ItemRetryState.IN_PROGRESS,
            retryState(ItemFailReason.DAILY_LIMIT, failedToday = true, limitReached = true, inProgress = true),
        )
    }

    @Test
    fun `정리 실패가 아니면 다시 정리 중이어도 버튼이 없다`() {
        assertEquals(ItemRetryState.HIDDEN, retryState(failReason = null, inProgress = true))
    }

    @Test
    fun `실패한 시각이 한국 날짜로 오늘이면 오늘 실패한 것이다`() {
        // 지금은 한국 시간 12/12 12:00, 오늘 시작은 12/11 15:00Z 다.
        val now = Instant.parse("2026-12-12T03:00:00Z")

        assertTrue(ItemRetryState.failedToday(Instant.parse("2026-12-11T15:00:00Z"), now))
        assertFalse(ItemRetryState.failedToday(Instant.parse("2026-12-11T14:59:59Z"), now))
        assertFalse(ItemRetryState.failedToday(failedAt = null, now))
    }

    @Test
    fun `정리 실패면 재분류 버튼이 없다`() {
        assertEquals(ItemReclassifyState.HIDDEN, reclassifyState(item(ProcessStatus.FAILED)))
    }

    @Test
    fun `직접 고른 카테고리나 AI 가 고른 기타가 아닌 카테고리가 있으면 재분류 버튼이 없다`() {
        assertEquals(ItemReclassifyState.HIDDEN, reclassifyState(item(category = Category.PLACE)))
        assertEquals(
            ItemReclassifyState.HIDDEN,
            reclassifyState(item(category = Category.ETC, categorySource = CategorySource.USER)),
        )
    }

    @Test
    fun `정리 전이나 정리 중이면 재분류할 준비가 안 됐다`() {
        assertEquals(ItemReclassifyState.NOT_READY, reclassifyState(item(ProcessStatus.PENDING)))
        assertEquals(ItemReclassifyState.NOT_READY, reclassifyState(item(ProcessStatus.PROCESSING)))
    }

    @Test
    fun `정리가 끝난 미분류 저장물은 마지막 분류 뒤에 메모를 고쳤으면 재분류할 수 있다`() {
        assertEquals(ItemReclassifyState.AVAILABLE, reclassifyState(item()))
    }

    @Test
    fun `AI 가 기타로 분류한 저장물도 마지막 분류 뒤에 메모를 고쳤으면 재분류할 수 있다`() {
        assertEquals(ItemReclassifyState.AVAILABLE, reclassifyState(item(category = Category.ETC)))
    }

    @Test
    fun `마지막 분류 뒤에 메모를 고치지 않았으면 메모를 고쳐야 재분류할 수 있다`() {
        assertEquals(
            ItemReclassifyState.MEMO_NOT_CHANGED,
            reclassifyState(item(), lastClassifiedAt = MEMO_WRITTEN_AT, limitReached = true),
        )
        assertEquals(ItemReclassifyState.MEMO_NOT_CHANGED, reclassifyState(item(memo = null)))
    }

    @Test
    fun `재분류 중이면 다시 누를 수 없고 분류 중으로 보인다`() {
        assertEquals(
            ItemReclassifyState.IN_PROGRESS,
            reclassifyState(item(), reclassifying = true, lastClassifiedAt = MEMO_WRITTEN_AT, limitReached = true),
        )
    }

    @Test
    fun `정리 실패 저장물을 메모로 분류하는 중이면 분류 중으로 보인다`() {
        assertEquals(ItemReclassifyState.IN_PROGRESS, reclassifyState(item(ProcessStatus.FAILED), reclassifying = true))
    }

    @Test
    fun `재분류 중에 카테고리를 직접 고르면 재분류 버튼이 없다`() {
        assertEquals(
            ItemReclassifyState.HIDDEN,
            reclassifyState(
                item(category = Category.PLACE, categorySource = CategorySource.USER),
                reclassifying = true,
            ),
        )
    }

    @Test
    fun `오늘 재분류를 다 썼으면 미분류 저장물도 누를 수 없다`() {
        assertEquals(ItemReclassifyState.LIMIT_REACHED, reclassifyState(item(), limitReached = true))
    }

    @Test
    fun `오늘 재분류를 다 써도 정리 전이면 준비가 안 된 것으로 보인다`() {
        assertEquals(ItemReclassifyState.NOT_READY, reclassifyState(item(ProcessStatus.PENDING), limitReached = true))
    }

    private fun retryState(
        failReason: ItemFailReason?,
        failedToday: Boolean = false,
        limitReached: Boolean = false,
        inProgress: Boolean = false,
    ) = ItemRetryState.of(failReason, failedToday, limitReached, inProgress)

    @Test
    fun `AI 가 고른 카테고리가 있는 정리 실패 저장물도 메모 자동 분류 중이면 분류 중이고 아니면 보이지 않는다`() {
        val item = item(processStatus = ProcessStatus.FAILED, category = Category.PLACE)

        assertEquals(ItemReclassifyState.IN_PROGRESS, reclassifyState(item, reclassifying = true))
        assertEquals(ItemReclassifyState.HIDDEN, reclassifyState(item))
    }

    private fun reclassifyState(
        item: SavedItem,
        reclassifying: Boolean = false,
        lastClassifiedAt: Instant? = LAST_CLASSIFIED_AT,
        limitReached: Boolean = false,
    ) = ItemReclassifyState.of(item, reclassifying, lastClassifiedAt, limitReached)

    /** 기본은 마지막 분류 뒤에 메모를 쓴 정리 완료 미분류 저장물이다. */
    private fun item(
        processStatus: ProcessStatus = ProcessStatus.DONE,
        category: Category? = null,
        categorySource: CategorySource? = category?.let { CategorySource.AI },
        memo: String? = "메모",
    ) = savedItem(
        processStatus = processStatus,
        failCode = if (processStatus == ProcessStatus.FAILED) ItemFailReason.TEMPORARY else null,
        category = category,
        categorySource = categorySource,
        memo = memo,
        memoWrittenAt = MEMO_WRITTEN_AT,
    )

    companion object {
        private val LAST_CLASSIFIED_AT = Instant.parse("2026-12-01T00:00:00Z")
        private val MEMO_WRITTEN_AT = LAST_CLASSIFIED_AT.plusSeconds(60)
    }
}
