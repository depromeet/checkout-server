package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.common.error.CommonError
import com.depromeet.checkout.core.image.ImageFolder
import com.depromeet.checkout.core.image.ImageKey
import com.depromeet.checkout.core.job.FakeProcessingJobRepository
import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.link.CollectLevel
import com.depromeet.checkout.core.llm.LlmError
import com.depromeet.checkout.core.member.FakeMemberRepository
import com.depromeet.checkout.core.member.TermsAction
import com.depromeet.checkout.core.member.TermsAgreement
import com.depromeet.checkout.core.member.TermsType
import com.depromeet.checkout.core.member.agreedMember
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** 카드의 정리 상태 확인(S-12), 확인이 필요한 정보(S-13), 현황의 확인이 필요한 정보 수(S-1). spec `be/api-collection.md` 7절. */
class ItemAttentionTest {
    private val clock = FixedClock(NOW)
    private val items = FakeSavedItemRepository()
    private val members = FakeMemberRepository()
    private val jobs = FakeProcessingJobRepository { items.findById(it)?.memberId }
    private val service = itemService(items, members, jobs, clock = clock)
    private val memberId = members.save(agreedMember()).id!!

    @Test
    fun `정리 상태 확인은 정리가 끝난 저장물도 지금 카드로 요청한 순서대로 준다`() {
        val processing = put(savedItem(processStatus = ProcessStatus.PROCESSING, category = null))
        val done = put(savedItem(category = Category.PLACE))
        val failed = failed()

        val cards = status(failed, processing, done).items

        assertEquals(listOf(failed, processing, done), cards.map { it.itemId })
        assertEquals(
            listOf(ProcessStatus.FAILED, ProcessStatus.PROCESSING, ProcessStatus.DONE),
            cards.map { it.processStatus },
        )
        assertEquals(listOf(Category.ETC, null, Category.PLACE), cards.map { it.category })
    }

    @Test
    fun `정리 상태 확인의 카드는 목록의 카드와 같다`() {
        val ids = listOf(
            put(savedItem(processStatus = ProcessStatus.PENDING, category = null)),
            put(savedItem(category = null, memo = "메모", memoWrittenAt = BASE)).also { classify(it) },
            failed().also { service.retry(memberId, it) },
            put(savedItem(imageId = image(), category = null)),
        )

        val cards = status(*ids.toLongArray()).items

        val listed = service.list(memberId, ItemFilter.ALL, null, 20, ItemListCondition(includeUnfinished = true)).items
        assertEquals(listed.associateBy { it.itemId }, cards.associateBy { it.itemId })
        assertEquals(listOf(false, true, false, false), cards.map { it.classifying })
        assertEquals(listOf(false, false, true, false), cards.map { it.retrying })
    }

    @Test
    fun `정리 상태 확인은 지운 것과 다른 회원의 것과 없는 것을 빼고 같은 번호는 한 번만 준다`() {
        val mine = put(savedItem())
        val deleted = put(savedItem(deletedAt = NOW))
        val others = put(savedItem(), owner = members.save(agreedMember()).id!!)

        assertEquals(listOf(mine), status(mine, deleted, others, 999, mine).items.map { it.itemId })
    }

    @Test
    fun `정리 상태 확인의 ids 가 1 ~ 50개가 아니거나 빈 원소가 있으면 INVALID_INPUT 이다`() {
        @Suppress("UNCHECKED_CAST")
        val withNull = listOf(1L, null) as List<Long>

        for (ids in listOf(emptyList(), (1L..51).toList(), withNull)) {
            val error = assertFailsWith<AppException> { service.cardStatus(memberId, ids) }
            assertEquals(CommonError.INVALID_INPUT, error.errorCode)
        }
        assertEquals(emptyList(), service.cardStatus(memberId, (1L..50).toList()).items)
    }

    @Test
    fun `정리 상태 확인과 현황의 확인이 필요한 정보 수는 두 묶음의 개수를 더한 것이다`() {
        repeat(2) { failed() }
        linkOnly()
        put(savedItem())
        put(savedItem(processStatus = ProcessStatus.PENDING, category = null))
        failed(ItemFailReason.ACCESS_DENIED)

        val counts = assertNotNull(service.attention(memberId, AttentionGroup.MEMO, null, 20).counts)

        assertEquals(ItemAttentionCounts(retry = 2, memo = 1), counts)
        assertEquals(3, counts.total)
        assertEquals(3, status(999).attentionCount)
        assertEquals(3, service.summary(memberId).attentionCount)
        assertEquals(3, service.summary(memberId, includeUnfinished = true).attentionCount)
    }

    @Test
    fun `묶음마다 그 저장물만 최근 저장순으로 주고 개수는 첫 페이지에만 준다`() {
        val failed = (1L..3).map { failed(savedAt = BASE.plusSeconds(it)) }.reversed()
        val linkOnly = linkOnly()

        val first = service.attention(memberId, AttentionGroup.RETRY, cursor = null, size = 2)
        val second = service.attention(memberId, AttentionGroup.RETRY, first.nextCursor?.encode(), size = 2)
        val memo = service.attention(memberId, AttentionGroup.MEMO, cursor = null, size = 2)

        assertEquals(failed.take(2), first.ids())
        assertEquals(failed.drop(2), second.ids())
        assertEquals(ItemAttentionCounts(retry = 3, memo = 1), first.counts)
        assertNull(second.counts)
        assertNull(second.nextCursor)
        assertEquals(listOf(linkOnly), memo.ids())
    }

    @Test
    fun `실패한 이유와 다시 정리할 수 있는지는 상세와 같다`() {
        val temporary = failed()
        val limitedToday = failed(ItemFailReason.DAILY_LIMIT).also { failByLimit(it, NOW) }
        val limitedYesterday = failed(ItemFailReason.DAILY_LIMIT).also {
            failByLimit(it, NOW.minus(Duration.ofDays(1)))
        }
        val retrying = failed().also { service.retry(memberId, it) }

        val states = assertSameAsDetail(AttentionGroup.RETRY)

        assertEquals(
            mapOf(
                temporary to ItemRetryState.AVAILABLE,
                limitedToday to ItemRetryState.WAIT_NEXT_DAY,
                limitedYesterday to ItemRetryState.AVAILABLE,
                retrying to ItemRetryState.IN_PROGRESS,
            ),
            states,
        )
    }

    @Test
    fun `오늘 다시 정리를 다 썼으면 상세처럼 한도를 다 쓴 것으로 준다`() {
        val waiting = failed()
        repeat(5) { put(savedItem()).also { id -> retryJob(id) } }

        assertEquals(mapOf(waiting to ItemRetryState.LIMIT_REACHED), assertSameAsDetail(AttentionGroup.RETRY))
    }

    @Test
    fun `메모가 필요한 묶음은 실패한 이유가 없고 다시 정리하기를 두지 않는다`() {
        linkOnly()

        val item = service.attention(memberId, AttentionGroup.MEMO, null, 20).items.single()

        assertNull(item.failReason)
        assertEquals(ItemRetryState.HIDDEN, item.retry)
        assertSameAsDetail(AttentionGroup.MEMO)
    }

    @Test
    fun `다시 정리하는 동안에도 목록과 개수에 남는다`() {
        val itemId = failed()

        service.retry(memberId, itemId)

        val page = service.attention(memberId, AttentionGroup.RETRY, null, 20)
        assertEquals(listOf(itemId), page.ids())
        assertEquals(true, page.items.single().card.retrying)
        assertEquals(1, status(itemId).attentionCount)
    }

    @Test
    fun `메모를 저장하거나 카테고리를 직접 고르거나 지우면 바로 빠진다`() {
        service.writeMemo(memberId, failed(), "메모")
        service.chooseCategory(memberId, failed(), Category.PLACE)
        service.delete(memberId, failed())
        service.writeMemo(memberId, linkOnly(), "메모")
        service.chooseCategory(memberId, linkOnly(), Category.PLACE)
        service.delete(memberId, linkOnly())

        assertEquals(emptyList(), AttentionGroup.entries.flatMap { service.attention(memberId, it, null, 20).items })
        assertEquals(0, service.summary(memberId).attentionCount)
    }

    @Test
    fun `동의를 철회한 회원도 정리 상태 확인과 확인이 필요한 정보를 볼 수 있다`() {
        val itemId = failed()
        withdraw()

        assertEquals(listOf(itemId), service.attention(memberId, AttentionGroup.RETRY, null, 20).ids())
        assertEquals(1, status(itemId).attentionCount)
    }

    @Test
    fun `확인이 필요한 정보의 크기나 커서가 잘못되면 INVALID_INPUT 이다`() {
        for ((cursor, size) in listOf(null to 0, null to 51, "abc" to 20)) {
            val error = assertFailsWith<AppException> {
                service.attention(memberId, AttentionGroup.RETRY, cursor, size)
            }
            assertEquals(CommonError.INVALID_INPUT, error.errorCode)
        }
    }

    /** 목록의 모든 저장물이 상세(S-3)와 같은 값인지 보고, 저장물마다 다시 정리 상태를 준다. */
    private fun assertSameAsDetail(group: AttentionGroup): Map<Long, ItemRetryState> {
        val listed = service.attention(memberId, group, null, 20).items
        for (item in listed) {
            val detail = service.detail(memberId, item.card.itemId)
            assertEquals(detail.failReason to detail.retry, item.failReason to item.retry)
        }
        return listed.associate { it.card.itemId to it.retry }
    }

    private fun status(vararg ids: Long) = service.cardStatus(memberId, ids.toList())

    private fun ItemAttentionPage.ids() = items.map { it.card.itemId }

    private fun failed(reason: ItemFailReason = ItemFailReason.TEMPORARY, savedAt: Instant = BASE) = put(
        savedItem(
            processStatus = ProcessStatus.FAILED,
            failCode = reason,
            category = Category.ETC,
            createdAt = savedAt,
        ),
    )

    private fun linkOnly() = put(savedItem(collectLevel = CollectLevel.LINK_MEMO, category = null))

    private fun put(item: SavedItem, owner: Long = memberId): Long = items.put(item.copy(memberId = owner)).id!!

    private fun image(): UUID {
        val image = ItemImage(UUID.randomUUID(), memberId, ImageKey.create(ImageFolder.PHOTO), "a".repeat(64), NOW)
        items.insertImage(image)
        return image.id
    }

    private fun classify(itemId: Long) {
        checkNotNull(jobs.create(ProcessingJob.create(itemId, JobType.ANALYZE, JobReason.CATEGORY_CHANGED, NOW)))
    }

    private fun retryJob(itemId: Long) {
        val job = checkNotNull(jobs.create(ProcessingJob.create(itemId, JobType.ANALYZE, JobReason.RETRY, NOW)))
        jobs.failUnfinished(job.id!!, "TEST", null, NOW)
    }

    private fun failByLimit(itemId: Long, at: Instant) {
        val job = checkNotNull(jobs.create(ProcessingJob.create(itemId, JobType.ANALYZE, JobReason.INITIAL, at)))
        jobs.failUnfinished(job.id!!, LlmError.LLM_LIMIT_EXCEEDED.name, null, at)
    }

    private fun withdraw() = members.appendTermsAgreements(
        memberId,
        listOf(
            TermsAgreement(TermsType.AI_TRANSFER, TermsType.AI_TRANSFER.currentVersion, TermsAction.WITHDRAWN, NOW),
        ),
        NOW,
    )

    companion object {
        private val NOW = Instant.parse("2026-12-12T03:00:00Z")
        private val BASE = Instant.parse("2026-12-01T00:00:00Z")
    }
}
