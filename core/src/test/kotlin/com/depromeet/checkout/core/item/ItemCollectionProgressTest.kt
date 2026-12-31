package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.image.ImageFolder
import com.depromeet.checkout.core.image.ImageKey
import com.depromeet.checkout.core.job.FakeProcessingJobRepository
import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.job.ProcessingJob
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
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** 컬렉션 카드의 카테고리 · 정리 상태와 현황의 카테고리별 개수 · 정리 중인 개수(spec `be/api-collection.md` 7절). */
class ItemCollectionProgressTest {
    private val clock = FixedClock(NOW)
    private val items = FakeSavedItemRepository()
    private val members = FakeMemberRepository()
    private val jobs = FakeProcessingJobRepository { items.findById(it)?.memberId }
    private val service = itemService(items, members, jobs, clock = clock)
    private val memberId = members.save(agreedMember()).id!!

    @Test
    fun `카드는 저장물의 카테고리와 처리 상태를 준다`() {
        val expected = ProcessStatus.entries.associate { status ->
            val category = Category.PLACE.takeIf { status == ProcessStatus.DONE }
            put(status, category) to (status to category)
        }

        val cards = cards()

        assertEquals(expected, cards.associate { it.itemId to (it.processStatus to it.category) })
        assertEquals(emptyList(), cards.filter { it.classifying || it.retrying })
    }

    @Test
    fun `분석이 끝나 카테고리가 있어도 벡터를 만드는 동안은 정리 중으로 세고 카테고리 개수에는 세지 않는다`() {
        put(ProcessStatus.PROCESSING, Category.PLACE)

        assertEquals(
            ProcessStatus.PROCESSING to Category.PLACE,
            cards().single().let {
                it.processStatus to it.category
            },
        )
        assertEquals(1, summary().inProgressCount)
        assertEquals(0, count(Category.PLACE))
    }

    @Test
    fun `현황의 최근 카드도 목록과 같은 진행 상태와 카테고리를 준다`() {
        put(category = null, memo = "메모").also { classify(it, JobReason.CATEGORY_CHANGED) }
        clock.advance(Duration.ofMinutes(5))
        put(category = null, memo = "메모").also { classify(it, JobReason.CATEGORY_CHANGED) }
        service.retry(memberId, failed(Category.PLACE))

        val recent = summary().recent

        assertEquals(cards(), recent)
        assertEquals(
            listOf(1, 1, 1),
            listOf(
                recent.count { it.category == Category.ETC },
                recent.count { it.classifying },
                recent.count { it.retrying },
            ),
        )
    }

    @Test
    fun `이미 담은 이미지를 다시 담으면 그 카드의 진행 상태를 준다`() {
        val image = ItemImage(UUID.randomUUID(), memberId, ImageKey.create(ImageFolder.PHOTO), "a".repeat(64), NOW)
        items.insertImage(image)
        val itemId = items.put(
            savedItem(memberId = memberId, imageId = image.id, category = null, memo = "메모", memoWrittenAt = BASE),
        ).id!!
        classify(itemId, JobReason.CATEGORY_CHANGED)

        val result = service.saveImage(memberId, image.id.toString(), memo = null)

        assertEquals(itemId to true, result.card.itemId to result.alreadySaved)
        assertEquals(true, result.card.classifying)
    }

    @Test
    fun `메모 자동 분류 중이거나 재분류 중인 카드는 분류 중이다`() {
        val memoClassify = failed(category = null, memo = "메모").also { classify(it) }
        val reclassify = put(category = null, memo = "메모").also { classify(it, JobReason.CATEGORY_CHANGED) }
        put(category = null)

        assertEquals(setOf(memoClassify, reclassify), cards().filter { it.classifying }.ids())
        assertEquals(emptySet(), cards().filter { it.retrying }.ids())
    }

    @Test
    fun `카테고리가 있는 정리 실패를 다시 정리하는 카드는 정리 실패 그대로 다시 정리 중이다`() {
        val retrying = failed(Category.PLACE)
        failed(Category.PLACE)
        service.retry(memberId, retrying)

        val card = cards().single { it.retrying }

        assertEquals(retrying to ProcessStatus.FAILED, card.itemId to card.processStatus)
    }

    @Test
    fun `다시 정리의 내용 정리가 끝나고 메모 벡터 작업이 마무리하는 동안에도 다시 정리 중이다`() {
        val itemId = failed(Category.PLACE)
        service.retry(memberId, itemId)
        val job = jobs.findLatestAnalyze(itemId)!!
        jobs.complete(job.id!!, jobs.start(job.id, NOW, NOW)!!, NOW)
        jobs.create(ProcessingJob.create(itemId, JobType.EMBED, JobReason.MEMO_CHANGED, NOW))

        assertEquals(setOf(itemId), cards().filter { it.retrying }.ids())
    }

    @Test
    fun `분류 중에 카테고리를 직접 고르면 분류 중이 아니다`() {
        val itemId = put(category = null, memo = "메모").also { classify(it, JobReason.CATEGORY_CHANGED) }

        service.chooseCategory(memberId, itemId, Category.PLACE)

        assertEquals(false to Category.PLACE, cards().single().let { it.classifying to it.category })
        assertEquals(0, summary().inProgressCount)
    }

    @Test
    fun `동의를 철회하면 분류 중도 다시 정리 중도 아니고 카테고리도 그대로다`() {
        put(category = null, memo = "메모").also { classify(it, JobReason.CATEGORY_CHANGED) }
        service.retry(memberId, failed(Category.PLACE))
        clock.advance(Duration.ofSeconds(1))
        withdraw()
        clock.advance(Duration.ofMinutes(5))

        assertEquals(emptyList(), cards().filter { it.classifying || it.retrying })
        assertEquals(setOf(null, Category.PLACE), cards().map { it.category }.toSet())
        assertEquals(0, summary().inProgressCount)
        assertEquals(0, count(Category.ETC))
    }

    @Test
    fun `분류가 5분을 넘기면 저장하기 전에도 카드와 현황이 기타로 준다`() {
        val reclassify = put(category = null, memo = "메모", ogImageUrl = "https://a.b/new")
            .also { classify(it, JobReason.CATEGORY_CHANGED) }
        val memoClassify = failed(Category.PLACE, memo = "메모").also { classify(it) }
        put(category = Category.ETC, ogImageUrl = "https://a.b/old", savedAt = BASE.minusSeconds(1))
        clock.advance(Duration.ofMinutes(5))

        val cards = cards().associateBy { it.itemId }
        val summary = summary()

        for (id in listOf(reclassify, memoClassify)) {
            assertEquals(service.detail(memberId, id).category, cards.getValue(id).category)
            assertEquals(false to Category.ETC, cards.getValue(id).let { it.classifying to it.category })
        }
        assertEquals(0, summary.inProgressCount)
        assertEquals(3, summary.categories.single { it.category == Category.ETC }.count)
        assertEquals("https://a.b/new", summary.categories.single { it.category == Category.ETC }.thumbnailUrl)
        assertEquals(0, count(Category.PLACE))
    }

    @Test
    fun `5분을 넘긴 분류는 그 저장물이 컬렉션에 들어갈 때만 기타로 센다`() {
        failed(category = null, memo = "메모").also { classify(it) }
        clock.advance(Duration.ofMinutes(5))

        assertEquals(1, count(Category.ETC))
        assertEquals(0, service.summary(memberId).categories.sumOf { it.count })
    }

    @Test
    fun `분류가 오류로 끝났는데 아직 기타로 저장하지 않았어도 카드와 현황이 기타로 준다`() {
        val itemId = put(category = null, memo = "메모").also { classify(it, JobReason.CATEGORY_CHANGED) }
        jobs.failUnfinished(jobs.findLatestAnalyze(itemId)!!.id!!, "TEST", null, NOW)

        assertEquals(Category.ETC, cards().single().category)
        assertEquals(1, count(Category.ETC))
    }

    @Test
    fun `메모를 지워 결과 없이 끝날 분류는 5분을 넘겨도 기타로 세지 않는다`() {
        failed(category = null, memo = null).also { classify(it) }
        clock.advance(Duration.ofMinutes(5))

        assertNull(cards().single().category)
        assertEquals(0, count(Category.ETC))
    }

    @Test
    fun `현황은 모든 카테고리를 정해진 순서로 주고 없는 카테고리는 0개다`() {
        repeat(2) { put(category = Category.PLACE) }
        put(category = Category.BENEFIT)
        put(category = null)

        val categories = summary().categories

        assertEquals(service.categories(), categories.map { it.category })
        val expected = mapOf(Category.PLACE to 2L, Category.BENEFIT to 1L)
        assertEquals(service.categories().map { expected[it] ?: 0L }, categories.map { it.count })
    }

    @Test
    fun `카테고리의 썸네일은 썸네일이 있는 가장 최근 저장물의 것이고 없으면 null 이다`() {
        put(category = Category.PLACE, ogImageUrl = "https://a.b/old", savedAt = BASE)
        put(category = Category.PLACE, ogImageUrl = "https://a.b/recent", savedAt = BASE.plusSeconds(1))
        put(category = Category.PLACE, ogImageUrl = null, savedAt = BASE.plusSeconds(2))
        put(category = Category.DESIGN, ogImageUrl = " ")

        val thumbnails = summary().categories.associate { it.category to it.thumbnailUrl }

        assertEquals("https://a.b/recent", thumbnails[Category.PLACE])
        assertNull(thumbnails[Category.DESIGN])
        assertNull(thumbnails[Category.ETC])
    }

    @Test
    fun `카테고리의 썸네일이 이미지 저장물의 것이면 담은 이미지를 여는 주소를 준다`() {
        val image = ItemImage(UUID.randomUUID(), memberId, ImageKey.create(ImageFolder.PHOTO), "a".repeat(64), NOW)
        items.insertImage(image)
        items.put(savedItem(memberId = memberId, imageId = image.id, ogImageUrl = null, category = Category.PLACE))

        val summary = summary()

        val url = assertNotNull(summary.recent.single().thumbnailUrl)
        assertEquals(url, summary.categories.single { it.category == Category.PLACE }.thumbnailUrl)
    }

    @Test
    fun `정리 중인 개수는 정리 전 정리 중 다시 정리 중 분류 중을 센다`() {
        put(ProcessStatus.PENDING, null)
        put(ProcessStatus.PROCESSING, null)
        put(category = null, memo = "메모").also { classify(it, JobReason.CATEGORY_CHANGED) }
        failed(category = null, memo = "메모").also { classify(it) }
        service.retry(memberId, failed(Category.PLACE))
        put()
        failed(Category.PLACE)

        assertEquals(5, service.summary(memberId).inProgressCount)
        assertEquals(5, service.summary(memberId, includeUnfinished = true).inProgressCount)
    }

    @Test
    fun `분류 중이면서 다시 정리 중인 저장물도 정리 중인 개수에 한 번만 센다`() {
        val itemId = failed(Category.PLACE, memo = "메모").also { classify(it) }
        jobs.create(ProcessingJob.create(itemId, JobType.EMBED, JobReason.RETRY, NOW))

        val card = cards().single()

        assertEquals(true to true, card.classifying to card.retrying)
        assertEquals(1, summary().inProgressCount)
    }

    @Test
    fun `삭제한 저장물과 다른 회원의 저장물은 정리 중인 개수와 카테고리 개수에 세지 않는다`() {
        val other = members.save(agreedMember()).id!!
        listOf(memberId to NOW, other to null).forEach { (owner, deletedAt) ->
            put(ProcessStatus.PENDING, null, owner = owner, deletedAt = deletedAt)
            put(category = Category.PLACE, owner = owner, deletedAt = deletedAt)
            put(category = null, memo = "메모", owner = owner, deletedAt = deletedAt)
                .also { classify(it, JobReason.CATEGORY_CHANGED) }
        }

        val summary = summary()

        assertEquals(0, summary.inProgressCount)
        assertEquals(0, summary.categories.sumOf { it.count })
    }

    private fun cards() = service.list(
        memberId,
        ItemFilter.ALL,
        cursor = null,
        size = 20,
        ItemListCondition(includeUnfinished = true),
    ).items

    private fun summary() = service.summary(memberId, includeUnfinished = true)

    private fun count(category: Category) = summary().categories.single { it.category == category }.count

    private fun List<ItemCard>.ids() = map { it.itemId }.toSet()

    private fun classify(itemId: Long, reason: JobReason = JobReason.MEMO_CLASSIFY) {
        val job = checkNotNull(jobs.create(ProcessingJob.create(itemId, JobType.ANALYZE, reason, clock.instant())))
        jobs.start(job.id!!, clock.instant(), clock.instant())
    }

    private fun failed(category: Category?, memo: String? = null) = put(ProcessStatus.FAILED, category, memo)

    private fun put(
        status: ProcessStatus = ProcessStatus.DONE,
        category: Category? = Category.CONTENT,
        memo: String? = null,
        ogImageUrl: String? = null,
        savedAt: Instant = BASE,
        owner: Long = memberId,
        deletedAt: Instant? = null,
    ): Long = items.put(
        savedItem(
            memberId = owner,
            processStatus = status,
            failCode = ItemFailReason.TEMPORARY.takeIf { status == ProcessStatus.FAILED },
            category = category,
            memo = memo,
            memoWrittenAt = memo?.let { savedAt },
            ogImageUrl = ogImageUrl,
            createdAt = savedAt,
            deletedAt = deletedAt,
        ),
    ).id!!

    private fun withdraw() = members.appendTermsAgreements(
        memberId,
        listOf(
            TermsAgreement(
                TermsType.AI_TRANSFER,
                TermsType.AI_TRANSFER.currentVersion,
                TermsAction.WITHDRAWN,
                clock.instant(),
            ),
        ),
        clock.instant(),
    )

    companion object {
        private val NOW = Instant.parse("2026-12-12T03:00:00Z")
        private val BASE = Instant.parse("2026-12-01T00:00:00Z")
    }
}
