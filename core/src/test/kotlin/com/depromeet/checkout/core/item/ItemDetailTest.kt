package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.link.CollectLevel
import com.depromeet.checkout.core.link.FakeRegistrableDomains
import com.depromeet.checkout.core.link.Platform
import org.junit.jupiter.api.Test
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ItemDetailTest {
    private fun detailOf(
        item: SavedItem,
        reclassifying: Boolean = false,
        lastClassifiedAt: Instant? = null,
        reclassifyLimitReached: Boolean = false,
        retryFailedToday: Boolean = false,
        retryLimitReached: Boolean = false,
        retryInProgress: Boolean = false,
    ) = ItemDetail.of(
        item,
        FakeRegistrableDomains(),
        ReclassifyProgress(inProgress = reclassifying, result = null),
        lastClassifiedAt,
        reclassifyLimitReached,
        retryFailedToday,
        retryLimitReached,
        retryInProgress,
    )

    @Test
    fun `원문 주소의 도메인으로 플랫폼 이름을 정한다`() {
        val item = savedItem(id = 1, originalUrl = "https://brunch.co.kr/@abc/1")

        assertEquals("브런치", detailOf(item).platformName)
    }

    @Test
    fun `표에 없는 도메인의 플랫폼 이름은 등록 도메인의 이름 부분이다`() {
        val item = savedItem(id = 1, originalUrl = "https://blog.example.com/1")

        assertEquals("example", detailOf(item).platformName)
    }

    @Test
    fun `원문 주소에 유튜브 시작 시점을 붙인다`() {
        val item = savedItem(
            id = 1,
            platform = Platform.YOUTUBE,
            originalUrl = "https://www.youtube.com/watch?v=abc",
            videoStartSeconds = 90,
        )

        assertEquals("https://www.youtube.com/watch?v=abc&t=90", detailOf(item).originalUrl)
    }

    @Test
    fun `정리할 때 만든 요약을 준다`() {
        val item = savedItem(id = 1, summary = "성수동 브런치 가게 세 곳을 비교한 글이다.")

        assertEquals("성수동 브런치 가게 세 곳을 비교한 글이다.", detailOf(item).summary)
    }

    @Test
    fun `링크만 저장된 자료는 요약이 없다`() {
        val item = savedItem(id = 1, collectLevel = CollectLevel.LINK_MEMO, summary = null)

        val detail = detailOf(item)

        assertTrue(detail.linkOnly)
        assertNull(detail.summary)
    }

    @Test
    fun `원문을 연 적이 있으면 확인이고 북마크한 시각이 있으면 북마크다`() {
        val item = savedItem(id = 1, confirmedAt = AT, bookmarkedAt = AT)

        val detail = detailOf(item)

        assertTrue(detail.confirmed)
        assertTrue(detail.bookmarked)
    }

    @Test
    fun `정리 실패 저장물은 원인과 버튼 상태를 함께 준다`() {
        val item = savedItem(id = 1, processStatus = ProcessStatus.FAILED, failCode = ItemFailReason.ACCESS_DENIED)

        val detail = detailOf(item)

        assertEquals(ItemFailReason.ACCESS_DENIED, detail.failReason)
        assertEquals(ItemRetryState.HIDDEN, detail.retry)
        assertEquals(ItemReclassifyState.HIDDEN, detail.reclassify)
        assertFalse(detail.linkOnly)
    }

    @Test
    fun `정리 실패가 아니면 실패 원인이 없다`() {
        val detail = detailOf(savedItem(id = 1, processStatus = ProcessStatus.DONE))

        assertNull(detail.failReason)
        assertEquals(ItemRetryState.HIDDEN, detail.retry)
    }

    @Test
    fun `원인이 기록되지 않은 정리 실패는 일시적 오류로 본다`() {
        val detail = detailOf(savedItem(id = 1, processStatus = ProcessStatus.FAILED, failCode = null))

        assertEquals(ItemFailReason.TEMPORARY, detail.failReason)
        assertEquals(ItemRetryState.AVAILABLE, detail.retry)
    }

    @Test
    fun `정리 한도로 실패한 날이면 다음 날을 기다린다`() {
        val item = savedItem(id = 1, processStatus = ProcessStatus.FAILED, failCode = ItemFailReason.DAILY_LIMIT)

        assertEquals(ItemRetryState.WAIT_NEXT_DAY, detailOf(item, retryFailedToday = true).retry)
    }

    @Test
    fun `오늘 다시 정리를 다 썼으면 누를 수 없다`() {
        val item = savedItem(id = 1, processStatus = ProcessStatus.FAILED, failCode = ItemFailReason.TEMPORARY)

        assertEquals(ItemRetryState.LIMIT_REACHED, detailOf(item, retryLimitReached = true).retry)
    }

    @Test
    fun `정리가 끝난 미분류 링크만 저장물은 메모를 쓰면 링크만이고 재분류할 수 있다`() {
        val item = savedItem(
            id = 1,
            collectLevel = CollectLevel.LINK_MEMO,
            title = null,
            category = null,
            memo = "메모",
            memoWrittenAt = AT,
        )

        val detail = detailOf(item)

        assertTrue(detail.linkOnly)
        assertEquals(ItemReclassifyState.AVAILABLE, detail.reclassify)
    }

    @Test
    fun `재분류 중인 미분류 저장물은 재분류 버튼이 분류 중이고 처리 상태는 정리 완료다`() {
        val item = savedItem(id = 1, category = null)

        val detail = detailOf(item, reclassifying = true)

        assertEquals(ItemReclassifyState.IN_PROGRESS, detail.reclassify)
        assertEquals(ProcessStatus.DONE, detail.processStatus)
    }

    @Test
    fun `오늘 재분류를 다 썼으면 재분류 버튼이 한도에 걸린다`() {
        val item = savedItem(id = 1, category = null, memo = "메모", memoWrittenAt = AT)

        val detail = detailOf(item, reclassifyLimitReached = true)

        assertEquals(ItemReclassifyState.LIMIT_REACHED, detail.reclassify)
    }

    @Test
    fun `마지막 분류 뒤에 메모를 고치지 않았으면 재분류 버튼이 메모를 고쳐야 한다고 보인다`() {
        val item = savedItem(id = 1, category = null, memo = "메모", memoWrittenAt = AT)

        val detail = detailOf(item, lastClassifiedAt = AT.plusSeconds(1))

        assertEquals(ItemReclassifyState.MEMO_NOT_CHANGED, detail.reclassify)
    }

    companion object {
        private val AT = Instant.parse("2026-12-02T00:00:00Z")
    }

    @Test
    fun `내용을 읽지 못했는지는 링크만 저장됐는지와 같고 메모가 있어도 참이다`() {
        val linkOnly = savedItem(id = 1, collectLevel = CollectLevel.LINK_MEMO, memo = "메모")
        val others = listOf(
            savedItem(id = 1),
            savedItem(id = 1, collectLevel = CollectLevel.LINK_MEMO, processStatus = ProcessStatus.PENDING),
            savedItem(id = 1, collectLevel = CollectLevel.LINK_MEMO, processStatus = ProcessStatus.FAILED),
        )

        assertTrue(detailOf(linkOnly).contentUnreadable)
        assertTrue(detailOf(linkOnly).linkOnly)
        assertTrue(others.map { detailOf(it) }.none { it.contentUnreadable || it.linkOnly })
    }
}
