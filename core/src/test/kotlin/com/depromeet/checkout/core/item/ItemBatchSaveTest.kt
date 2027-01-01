package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.common.error.CommonError
import com.depromeet.checkout.core.common.error.ErrorCode
import com.depromeet.checkout.core.job.FakeJobQueue
import com.depromeet.checkout.core.job.FakeProcessingJobRepository
import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobStatus
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.member.AuthError
import com.depromeet.checkout.core.member.FakeMemberRepository
import com.depromeet.checkout.core.member.agreedMember
import com.depromeet.checkout.core.member.aiTransferWithdrawnMember
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 링크 한 번에 담기(I-7), 진행 상황(I-8), 확인(I-9). spec `be/api-import.md` 7절. */
class ItemBatchSaveTest {
    private val clock = FixedClock(NOW)
    private val items = FakeSavedItemRepository()
    private val members = FakeMemberRepository()
    private val jobs = FakeProcessingJobRepository { items.findById(it)?.memberId }
    private val queue = FakeJobQueue()
    private val settings =
        ItemLimitSettings(linkWeekly = 120, retryDaily = 5, reclassifyDaily = 5, imageWeekly = 50, imageBatch = 20)
    private val service = itemService(items, members, jobs, queue, settings, clock = clock)
    private val memberId = members.save(agreedMember()).id!!

    @Test
    fun `새로 담은 링크는 정리 전이고 목록에서 보낸 순서대로 보이며 담은 방법과 고른 곳을 남긴다`() {
        val result = save(links(3), source = ImportSource.NOTION)

        assertTrue(result.created)
        assertEquals(0, result.duplicateCount)
        assertEquals(ItemDailyLimit(3, 120, NEXT_MONDAY), result.limit)
        val batch = assertNotNull(result.batch)
        assertEquals(ItemType.LINK, batch.itemType)
        assertEquals(ImportBatchStatus.PROCESSING, batch.status)
        assertEquals(
            listOf(3, 0, 0, 0),
            listOf(batch.totalCount, batch.finishedCount, batch.failedCount, batch.attentionCount),
        )
        assertEquals(NOW, batch.createdAt)
        val cards = service.list(memberId, ItemFilter.ALL, null, 20, ItemListCondition(includeUnfinished = true)).items
        assertEquals(links(3), cards.map { items.findById(it.itemId)!!.originalUrl })
        cards.map { items.findById(it.itemId)!! }.forEach {
            assertEquals(ProcessStatus.PENDING, it.processStatus)
            assertEquals(SaveRoute.BATCH, it.saveRoute)
            assertEquals(ImportSource.NOTION, it.importSource)
            assertEquals(batch.batchId, it.importBatchId)
            assertEquals(NOW, it.createdAt)
        }
    }

    @Test
    fun `50개씩 묶은 처음 정리 작업을 보낸 순서로 만들고 바로 발행하지 않는다`() {
        save(links(120))

        val created = jobs.all()
        assertEquals(120, created.size)
        assertTrue(created.all { it.jobType == JobType.ANALYZE && it.reason == JobReason.INITIAL })
        assertTrue(created.all { it.status == JobStatus.PENDING && it.startedAt == null })
        assertEquals(links(120), created.map { items.findById(it.savedItemId)!!.originalUrl })
        assertEquals(listOf(50, 50, 20), created.groupBy { it.groupId }.values.map { it.size })
        assertEquals(created.chunked(50).map { it.first().id }, created.map { it.groupId }.distinct())
        assertTrue(queue.published.isEmpty())
    }

    @Test
    fun `이미 담은 링크와 요청 안에서 겹치는 링크는 빼고 담는다`() {
        service.save(memberId, "https://example.com/1", null)

        val result =
            save(
                listOf(
                    "https://www.example.com/1/",
                    "https://example.com/2",
                    "http://example.com/2",
                    "https://example.com/3",
                ),
            )

        assertEquals(2, result.duplicateCount)
        assertEquals(2, result.batch?.totalCount)
        assertEquals(3, result.limit.used)
    }

    @Test
    fun `모두 겹치면 담지 않고 batch 가 null 이며 그 요청은 기억하지 않는다`() {
        service.save(memberId, "https://example.com/1", null)
        val requestId = UUID.randomUUID().toString()

        val result = save(listOf("https://example.com/1", "https://example.com/1"), requestId)

        assertEquals(ImportBatchSaveResult(null, created = false, duplicateCount = 2, limit = result.limit), result)
        assertEquals(1, result.limit.used)
        assertTrue(save(links(3), requestId).created)
    }

    @Test
    fun `같은 requestId 로 다시 보내면 본문이 달라도 처음 담은 것을 지금 값으로 준다`() {
        val requestId = UUID.randomUUID().toString()
        val first = save(listOf("https://example.com/1", "https://example.com/1", "https://example.com/2"), requestId)
        settle(ProcessStatus.DONE, count = 1)

        val again = save(listOf("링크가 아니다"), requestId)

        assertEquals(false, again.created)
        assertEquals(first.batch!!.batchId, again.batch?.batchId)
        assertEquals(1, again.batch?.finishedCount)
        assertEquals(1, again.duplicateCount)
        assertEquals(2, again.limit.used)
    }

    @Test
    fun `requestId 는 회원마다 따로 본다`() {
        val requestId = UUID.randomUUID().toString()
        val mine = save(links(1), requestId)
        val other = members.save(agreedMember()).id!!

        val others = service.saveBatch(other, request(links(1), requestId))

        assertTrue(others.created)
        assertTrue(mine.batch!!.batchId != others.batch!!.batchId)
    }

    @Test
    fun `형식이 맞지 않으면 INVALID_INPUT 이고 아무것도 담지 않는다`() {
        val valid = request(links(1))
        listOf(
            valid.copy(requestId = null),
            valid.copy(requestId = "uuid 가 아니다"),
            valid.copy(itemType = null),
            valid.copy(urls = null),
            valid.copy(urls = emptyList()),
            valid.copy(urls = links(121)),
            valid.copy(imageIds = listOf("0f1e2d3c-0000-0000-0000-000000000000")),
            valid.copy(itemType = ItemType.IMAGE),
        ).forEach { assertRejected(CommonError.INVALID_INPUT, it) }
        assertTrue(items.findIdsIncludingDeleted(memberId).isEmpty())
    }

    @Test
    fun `담을 수 없는 링크가 하나라도 섞이면 아무것도 담지 않는다`() {
        assertRejected(ItemError.ITEM_INVALID_URL, request(links(2) + "링크가 아니다"))
        assertRejected(ItemError.ITEM_INVALID_URL, request(links(2) + null))
        assertRejected(ItemError.ITEM_URL_TOO_LONG, request(links(2) + "https://example.com/${"a".repeat(2_100)}"))

        assertTrue(items.findIdsIncludingDeleted(memberId).isEmpty())
        assertTrue(jobs.all().isEmpty())
    }

    @Test
    fun `이번 주 남은 개수보다 많으면 일부만 담지 않고 거절한다`() {
        service.save(memberId, "https://example.org/one", null)

        assertRejected(ItemError.ITEM_SAVE_LIMIT_EXCEEDED, request(links(120)))
        assertTrue(save(links(119)).created)
    }

    @Test
    fun `앞서 담은 것의 정리가 끝나지 않았으면 ITEM_BATCH_IN_PROGRESS 이고 끝나면 또 담을 수 있다`() {
        save(links(2))
        val next = request(listOf("https://example.net/1"))

        assertRejected(ItemError.ITEM_BATCH_IN_PROGRESS, next)
        // 모두 겹치는지를 먼저 본다.
        assertNull(save(links(2)).batch)
        settle(ProcessStatus.DONE, count = 2)

        assertTrue(service.saveBatch(memberId, next).created)
    }

    @Test
    fun `동의를 철회했으면 형식보다 먼저 거절한다`() {
        val withdrawn = members.save(aiTransferWithdrawnMember()).id!!

        val error = assertFailsWith<AppException> {
            service.saveBatch(withdrawn, request(emptyList()))
        }

        assertEquals(AuthError.AUTH_TERMS_AGREEMENT_REQUIRED, error.errorCode)
    }

    @Test
    fun `진행 상황은 정리가 끝난 것과 실패한 것과 지운 것을 끝난 개수로 센다`() {
        save(links(4))
        val ids = items.findPendingIds(memberId)
        items.updateProcessStatus(ids[0], ProcessStatus.DONE, null, NOW)
        items.failProcessing(ids[1], ItemFailReason.DAILY_LIMIT, NOW)
        items.delete(ids[2], NOW)

        val batch = assertNotNull(service.currentBatch(memberId))

        assertEquals(ImportBatchStatus.PROCESSING, batch.status)
        assertEquals(
            listOf(4, 3, 1, 1),
            listOf(batch.totalCount, batch.finishedCount, batch.failedCount, batch.attentionCount),
        )
    }

    @Test
    fun `모두 끝나면 DONE 이고 그 뒤 다시 정리해도 DONE 그대로다`() {
        save(links(2))
        items.findPendingIds(memberId).forEach { items.failProcessing(it, ItemFailReason.TEMPORARY, NOW) }
        jobs.all().forEach { jobs.failUnfinished(it.id!!, "TEST", null, NOW) }
        val done = assertNotNull(service.currentBatch(memberId))

        service.retry(memberId, items.findIdsIncludingDeleted(memberId).first())

        assertEquals(ImportBatchStatus.DONE, done.status)
        assertEquals(done, service.currentBatch(memberId))
    }

    @Test
    fun `하나씩 담은 것은 진행 상황에 세지 않고 담은 적이 없으면 null 이다`() {
        service.save(memberId, "https://example.com/1", null)

        assertNull(service.currentBatch(memberId))
    }

    @Test
    fun `가장 최근에 담은 것만 주고 확인하면 주지 않는다`() {
        val first = save(links(1)).batch!!
        settle(ProcessStatus.DONE, count = 1)
        clock.advance(java.time.Duration.ofMinutes(1))
        val second = save(listOf("https://example.net/1")).batch!!
        settle(ProcessStatus.DONE, count = 1)

        assertEquals(second.batchId, service.currentBatch(memberId)?.batchId)
        service.confirmBatch(memberId, second.batchId)
        service.confirmBatch(memberId, second.batchId)

        assertNull(service.currentBatch(memberId))
        service.confirmBatch(memberId, first.batchId)
    }

    @Test
    fun `정리가 끝나지 않은 것은 확인할 수 없고 없는 것과 다른 회원의 것은 404 다`() {
        val batch = save(links(1)).batch!!
        val other = members.save(agreedMember()).id!!

        assertFails(ItemError.ITEM_BATCH_IN_PROGRESS) { service.confirmBatch(memberId, batch.batchId) }
        assertFails(ItemError.ITEM_BATCH_NOT_FOUND) { service.confirmBatch(other, batch.batchId) }
        assertFails(ItemError.ITEM_BATCH_NOT_FOUND) { service.confirmBatch(memberId, 999) }
    }

    @Test
    fun `확인이 필요한 정보를 그때 담은 것만 볼 수 있고 없거나 다른 회원의 것이면 404 다`() {
        items.put(
            savedItem(memberId = memberId, processStatus = ProcessStatus.FAILED, failCode = ItemFailReason.TEMPORARY),
        )
        val batch = save(links(2)).batch!!
        val failed = items.findPendingIds(memberId).first()
        items.failProcessing(failed, ItemFailReason.TEMPORARY, NOW)
        val other = members.save(agreedMember()).id!!

        val page = service.attention(memberId, AttentionGroup.RETRY, null, 20, batch.batchId)

        assertEquals(listOf(failed), page.items.map { it.card.itemId })
        assertEquals(ItemAttentionCounts(retry = 1, memo = 0), page.counts)
        assertEquals(2, service.attention(memberId, AttentionGroup.RETRY, null, 20).items.size)
        assertFails(ItemError.ITEM_BATCH_NOT_FOUND) {
            service.attention(other, AttentionGroup.RETRY, null, 20, batch.batchId)
        }
        assertFails(ItemError.ITEM_BATCH_NOT_FOUND) { service.attention(memberId, AttentionGroup.RETRY, null, 20, 999) }
    }

    @Test
    fun `다시 동의하면 한 번에 담은 것은 묶음으로, 하나씩 담은 것은 바로 이어서 정리한다`() {
        val single = service.save(memberId, "https://example.org/one", null).card.itemId
        save(links(60))
        jobs.all().forEach { jobs.failUnfinished(it.id!!, "TEST", null, NOW) }
        queue.published.clear()

        service.resumePendingItems(memberId)

        val resumed = jobs.all().filter { it.status.isActive }
        assertEquals(listOf(single), queue.published.map { jobs.findById(it)!!.savedItemId })
        val grouped = resumed.filter { it.savedItemId != single }
        assertEquals(listOf(50, 10), grouped.groupBy { it.groupId!! }.values.map { it.size })
        assertEquals(links(60), grouped.map { items.findById(it.savedItemId)!!.originalUrl })
    }

    @Test
    fun `앞선 요청을 기다리다 주가 바뀌면 바뀐 주의 개수로 센다`() {
        clock.advance(Duration.between(NOW, NEXT_MONDAY.minusSeconds(1)))
        save(links(120))
        settle(ProcessStatus.DONE, 120)
        members.beforeLock = { clock.advance(Duration.ofSeconds(1)) }

        val result = save(listOf("https://example.com/next-week"))

        assertEquals(ItemDailyLimit(1, 120, NEXT_MONDAY.plus(Duration.ofDays(7))), result.limit)
        assertEquals(NEXT_MONDAY, result.batch?.createdAt)
    }

    private fun save(
        urls: List<String?>,
        requestId: String = UUID.randomUUID().toString(),
        source: ImportSource? = null,
    ): ImportBatchSaveResult = service.saveBatch(memberId, request(urls, requestId, source))

    private fun request(
        urls: List<String?>,
        requestId: String = UUID.randomUUID().toString(),
        source: ImportSource? = null,
    ) = ImportBatchRequest(requestId, ItemType.LINK, urls, imageIds = null, source = source)

    private fun links(count: Int) = (1..count).map { "https://example.com/$it" }

    /** 정리 전인 것 [count] 개의 정리를 끝낸다. */
    private fun settle(status: ProcessStatus, count: Int) =
        items.findPendingIds(memberId).take(count).forEach { items.updateProcessStatus(it, status, null, NOW) }

    private fun assertRejected(expected: ErrorCode, request: ImportBatchRequest) =
        assertFails(expected) { service.saveBatch(memberId, request) }

    private fun assertFails(expected: ErrorCode, call: () -> Unit) =
        assertEquals(expected, assertFailsWith<AppException> { call() }.errorCode)

    companion object {
        /** 2027-01-01 은 금요일이다. */
        private val NOW = Instant.parse("2027-01-01T03:00:00Z")
        private val NEXT_MONDAY = Instant.parse("2027-01-03T15:00:00Z")
    }
}
