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
import com.depromeet.checkout.core.member.FakeMemberRepository
import com.depromeet.checkout.core.member.agreedMember
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 목록(S-2)을 카테고리 · 링크/이미지 · 확인 여부로 거르기와 첫 페이지의 개수(spec `be/api-collection.md` 7절). */
class ItemListConditionTest {
    private val clock = FixedClock(NOW)
    private val items = FakeSavedItemRepository()
    private val members = FakeMemberRepository()
    private val jobs = FakeProcessingJobRepository { items.findById(it)?.memberId }
    private val service = itemService(items, members, jobs, clock = clock)
    private val memberId = members.save(agreedMember()).id!!

    @Test
    fun `카테고리를 고르면 그 카테고리의 저장물만 준다`() {
        val place = put(Category.PLACE)
        put(Category.DESIGN)
        put(category = null)

        assertEquals(setOf(place), ids(ItemListCondition(category = Category.PLACE)))
    }

    @Test
    fun `종류를 고르면 링크나 이미지만 준다`() {
        val link = put()
        val image = put(image = true)

        assertEquals(setOf(link), ids(ItemListCondition(itemType = ItemType.LINK)))
        assertEquals(setOf(image), ids(ItemListCondition(itemType = ItemType.IMAGE)))
    }

    @Test
    fun `확인 여부를 고르면 미확인이나 확인한 것만 준다`() {
        val unconfirmed = put()
        val confirmed = put(confirmed = true)

        assertEquals(setOf(unconfirmed), ids(ItemListCondition(confirmed = false)))
        assertEquals(setOf(confirmed), ids(ItemListCondition(confirmed = true)))
    }

    @Test
    fun `세 조건을 함께 고르면 모두 만족하는 저장물만 준다`() {
        val matched = put(Category.PLACE, image = true)
        put(Category.DESIGN, image = true)
        put(Category.PLACE)
        put(Category.PLACE, image = true, confirmed = true)

        val page = list(ItemListCondition(category = Category.PLACE, itemType = ItemType.IMAGE, confirmed = false))

        assertEquals(listOf(matched), page.items.map { it.itemId })
        assertEquals(1, page.count)
    }

    @Test
    fun `북마크 목록에서 미확인만 볼 수 있다`() {
        val matched = put(bookmarked = true)
        put(bookmarked = true, confirmed = true)
        put()

        assertEquals(setOf(matched), ids(ItemListCondition(confirmed = false), ItemFilter.BOOKMARKED))
    }

    @Test
    fun `미확인 목록에 미확인 조건을 더하면 미확인 목록과 같다`() {
        put()
        put(image = true)
        put(confirmed = true)

        val unconfirmed = list(ItemListCondition(), ItemFilter.UNCONFIRMED)

        assertEquals(2, unconfirmed.count)
        assertEquals(unconfirmed, list(ItemListCondition(confirmed = false), ItemFilter.UNCONFIRMED))
    }

    @Test
    fun `미확인 목록에 확인 조건을 더하면 비어 있다`() {
        put()
        put(confirmed = true)

        val page = list(ItemListCondition(confirmed = true), ItemFilter.UNCONFIRMED)

        assertEquals(0L to emptyList(), page.count to page.items)
    }

    @Test
    fun `링크와 이미지 개수는 종류와 확인 여부를 보지 않고 필터와 카테고리만 본다`() {
        repeat(3) { put(Category.PLACE, bookmarked = true) }
        put(Category.PLACE, bookmarked = true, confirmed = true)
        repeat(2) { put(Category.PLACE, image = true, bookmarked = true) }
        put(Category.PLACE)
        put(Category.DESIGN, image = true, bookmarked = true)

        for (itemType in listOf(null) + ItemType.entries) {
            for (confirmed in listOf(null, false, true)) {
                val condition = ItemListCondition(category = Category.PLACE, itemType = itemType, confirmed = confirmed)

                val counts = assertNotNull(list(condition, ItemFilter.BOOKMARKED).counts)

                assertEquals(4L to 2L, counts.link to counts.image, "$condition")
            }
        }
    }

    @Test
    fun `미확인 개수는 확인 여부를 보지 않고 필터와 카테고리와 종류만 본다`() {
        repeat(3) { put(Category.PLACE, bookmarked = true) }
        put(Category.PLACE, bookmarked = true, confirmed = true)
        repeat(2) { put(Category.PLACE, image = true, bookmarked = true) }
        put(Category.PLACE)
        put(Category.DESIGN, bookmarked = true)

        for ((itemType, expected) in mapOf(null to 5L, ItemType.LINK to 3L, ItemType.IMAGE to 2L)) {
            for (confirmed in listOf(null, false, true)) {
                val condition = ItemListCondition(category = Category.PLACE, itemType = itemType, confirmed = confirmed)

                assertEquals(expected, list(condition, ItemFilter.BOOKMARKED).counts?.unconfirmed, "$condition")
            }
        }
    }

    @Test
    fun `조건을 고르지 않아도 첫 페이지에 개수를 준다`() {
        put()
        put(image = true, confirmed = true)

        assertEquals(ItemListCounts(link = 1, image = 1, unconfirmed = 1), list(ItemListCondition()).counts)
    }

    @Test
    fun `이어 받는 페이지에는 개수가 없다`() {
        repeat(2) { put() }
        val cursor = assertNotNull(list(ItemListCondition(), size = 1).nextCursor).encode()

        val next = list(ItemListCondition(), cursor = cursor, size = 1)

        assertEquals(1, next.items.size)
        assertNull(next.count)
        assertNull(next.counts)
    }

    @Test
    fun `정리가 끝나지 않은 저장물도 보면 목록과 개수에 함께 들어간다`() {
        put()
        val pending = put(category = null, status = ProcessStatus.PENDING)
        val failed = put(category = null, status = ProcessStatus.FAILED, image = true)

        val without = list(ItemListCondition(confirmed = false))
        val with = list(ItemListCondition(includeUnfinished = true, confirmed = false))

        assertEquals(ItemListCounts(link = 1, image = 0, unconfirmed = 1), without.counts)
        assertEquals(ItemListCounts(link = 2, image = 1, unconfirmed = 3), with.counts)
        assertEquals(3, with.count)
        assertTrue(with.items.map { it.itemId }.containsAll(listOf(pending, failed)))
    }

    @Test
    fun `삭제한 저장물과 다른 회원의 저장물은 나오지 않고 세지 않는다`() {
        val other = members.save(agreedMember()).id!!
        for (image in listOf(false, true)) {
            put(Category.PLACE, image = image, deletedAt = NOW)
            put(Category.PLACE, image = image, owner = other)
        }

        val page = list(ItemListCondition(includeUnfinished = true, category = Category.PLACE, confirmed = false))

        assertEquals(emptyList(), page.items)
        assertEquals(0, page.count)
        assertEquals(ItemListCounts(link = 0, image = 0, unconfirmed = 0), page.counts)
    }

    @Test
    fun `같은 조건으로 이어 받으면 남은 저장물을 준다`() {
        val condition = ItemListCondition(category = Category.PLACE, itemType = ItemType.LINK, confirmed = false)
        val ids = (0L..2).map { put(Category.PLACE, savedAt = BASE.plusSeconds(it)) }
        put(Category.DESIGN)
        val cursor = assertNotNull(list(condition, size = 2).nextCursor).encode()

        val last = list(condition, cursor = cursor, size = 2)

        assertEquals(listOf(ids[0]), last.items.map { it.itemId })
        assertNull(last.nextCursor)
    }

    @Test
    fun `다른 조건으로 이어 받으면 INVALID_INPUT 이다`() {
        repeat(2) { put(Category.PLACE) }
        val condition = ItemListCondition(category = Category.PLACE)
        val cursor = assertNotNull(list(condition, size = 1).nextCursor).encode()

        listOf(
            ItemListCondition(),
            condition.copy(category = Category.DESIGN),
            condition.copy(itemType = ItemType.LINK),
            condition.copy(confirmed = false),
            condition.copy(includeUnfinished = true),
        ).forEach {
            val error = assertFailsWith<AppException>("$it") { list(it, cursor = cursor) }
            assertEquals(CommonError.INVALID_INPUT, error.errorCode)
        }
    }

    @Test
    fun `카테고리 목록은 현황의 그 카테고리 개수와 같은 저장물을 그 카테고리의 카드로 준다`() {
        for (status in ProcessStatus.entries) {
            put(Category.PLACE, status = status)
            put(category = null, status = status)
        }
        put(Category.ETC)
        // 자동 분류가 5분을 넘겨 오류로 끝났지만 아직 기타로 저장하지 않은 것
        put(Category.PLACE, status = ProcessStatus.FAILED, memo = "메모").also { classify(it) }
        put(category = null, status = ProcessStatus.FAILED, memo = "메모").also { classify(it) }
        put(category = null, memo = "메모").also { classify(it, JobReason.CATEGORY_CHANGED) }
        clock.advance(Duration.ofMinutes(5))

        for (includeUnfinished in listOf(false, true)) {
            for (summary in service.summary(memberId, includeUnfinished).categories) {
                val page = list(ItemListCondition(includeUnfinished, summary.category))

                val message = "$includeUnfinished ${summary.category}"
                assertEquals(summary.count, page.count, message)
                assertEquals(summary.count, page.counts?.link, message)
                assertEquals(summary.count, page.counts?.unconfirmed, message)
                assertEquals(summary.count.toInt(), page.items.size, message)
                assertTrue(page.items.all { it.category == summary.category }, message)
            }
        }
        assertEquals(4, list(ItemListCondition(includeUnfinished = true, category = Category.ETC)).count)
        assertEquals(2, list(ItemListCondition(includeUnfinished = true, category = Category.PLACE)).count)
    }

    private fun list(
        condition: ItemListCondition,
        filter: ItemFilter = ItemFilter.ALL,
        cursor: String? = null,
        size: Int = 50,
    ) = service.list(memberId, filter, cursor, size, condition)

    private fun ids(condition: ItemListCondition, filter: ItemFilter = ItemFilter.ALL) =
        list(condition, filter).items.map { it.itemId }.toSet()

    private fun classify(itemId: Long, reason: JobReason = JobReason.MEMO_CLASSIFY) {
        val job = checkNotNull(jobs.create(ProcessingJob.create(itemId, JobType.ANALYZE, reason, clock.instant())))
        jobs.start(job.id!!, clock.instant(), clock.instant())
    }

    private fun put(
        category: Category? = Category.CONTENT,
        status: ProcessStatus = ProcessStatus.DONE,
        image: Boolean = false,
        confirmed: Boolean = false,
        bookmarked: Boolean = false,
        memo: String? = null,
        savedAt: Instant = BASE,
        owner: Long = memberId,
        deletedAt: Instant? = null,
    ): Long = items.put(
        savedItem(
            memberId = owner,
            category = category,
            processStatus = status,
            failCode = ItemFailReason.TEMPORARY.takeIf { status == ProcessStatus.FAILED },
            confirmedAt = NOW.takeIf { confirmed },
            bookmarkedAt = NOW.takeIf { bookmarked },
            memo = memo,
            memoWrittenAt = memo?.let { savedAt },
            createdAt = savedAt,
            deletedAt = deletedAt,
            imageId = if (image) insertImage(owner) else null,
        ),
    ).id!!

    private fun insertImage(owner: Long): UUID {
        val image = ItemImage(UUID.randomUUID(), owner, ImageKey.create(ImageFolder.PHOTO), "a".repeat(64), NOW)
        items.insertImage(image)
        return image.id
    }

    companion object {
        private val NOW = Instant.parse("2026-12-12T03:00:00Z")
        private val BASE = Instant.parse("2026-12-01T00:00:00Z")
    }
}
