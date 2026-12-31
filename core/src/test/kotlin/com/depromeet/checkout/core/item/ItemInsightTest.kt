package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.image.FakeImageStorage
import com.depromeet.checkout.core.image.ImageFolder
import com.depromeet.checkout.core.image.ImageKey
import com.depromeet.checkout.core.job.FakeProcessingJobRepository
import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.member.FakeMemberRepository
import com.depromeet.checkout.core.member.agreedMember
import com.depromeet.checkout.core.member.aiTransferWithdrawnMember
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** 인사이트 한 줄(spec `be/api-collection.md` S-15, PRD INSIGHT-07). */
class ItemInsightTest {
    private val clock = FixedClock(NOW)
    private val items = FakeSavedItemRepository()
    private val members = FakeMemberRepository()
    private val jobs = FakeProcessingJobRepository { items.findById(it)?.memberId }
    private val service = itemService(items, members, jobs, clock = clock)
    private val memberId = members.save(agreedMember()).id!!

    @Test
    fun `가장 많이 담은 카테고리와 그 개수를 준다`() {
        repeat(3) { put(Category.PLACE) }
        repeat(4) { put(Category.DESIGN) }

        assertEquals(Category.DESIGN to 4L, categoryAndCount())
    }

    @Test
    fun `기타가 가장 많으면 그다음으로 많은 카테고리를 준다`() {
        repeat(5) { put(Category.ETC) }
        repeat(3) { put(Category.CONTENT) }

        assertEquals(Category.CONTENT to 3L, categoryAndCount())
    }

    @Test
    fun `개수가 같으면 카테고리 목록에서 앞의 것을 준다`() {
        repeat(3) { put(Category.BENEFIT) }
        repeat(3) { put(Category.SHOPPING) }

        assertEquals(Category.SHOPPING to 3L, categoryAndCount())
    }

    @Test
    fun `가장 많이 담은 카테고리가 2개면 없고 3개면 준다`() {
        repeat(2) { put(Category.PLACE) }
        repeat(2) { put(Category.DESIGN) }
        repeat(3) { put(Category.ETC) }
        assertNull(service.insight(memberId))

        put(Category.PLACE)

        assertEquals(Category.PLACE to 3L, categoryAndCount())
    }

    @Test
    fun `부른 때부터 정확히 30일 전에 저장한 것까지 세고 그보다 오래된 것은 세지 않는다`() {
        repeat(2) { put(Category.PLACE) }
        put(Category.PLACE, savedAt = NOW.minus(Duration.ofDays(30)))
        repeat(4) { put(Category.DESIGN, savedAt = NOW.minus(Duration.ofDays(30)).minusMillis(1)) }

        assertEquals(Category.PLACE to 3L, categoryAndCount())
    }

    @Test
    fun `썸네일은 그 카테고리에서 썸네일이 있는 것을 최근 저장순으로 3개까지 준다`() {
        for (day in 1L..4L) put(Category.PLACE, "https://a.b/$day", NOW.minus(Duration.ofDays(day)))
        put(Category.PLACE, ogImageUrl = null)
        put(Category.DESIGN, "https://a.b/design")

        assertEquals(listOf("https://a.b/1", "https://a.b/2", "https://a.b/3"), thumbnailUrls())
    }

    @Test
    fun `30일보다 오래된 저장물의 썸네일은 주지 않고 썸네일이 없으면 빈 목록이다`() {
        repeat(3) { put(Category.PLACE) }
        put(Category.PLACE, "https://a.b/old", NOW.minus(Duration.ofDays(31)))

        assertEquals(emptyList(), thumbnailUrls())
    }

    @Test
    fun `이미지 저장물의 썸네일은 담은 이미지를 여는 주소다`() {
        repeat(2) { put(Category.PLACE) }
        val image = ItemImage(UUID.randomUUID(), memberId, ImageKey.create(ImageFolder.PHOTO), "a".repeat(64), NOW)
        items.insertImage(image)
        val itemId = items.put(
            savedItem(
                memberId = memberId,
                imageId = image.id,
                ogImageUrl = null,
                category = Category.PLACE,
                createdAt = NOW,
            ),
        ).id!!

        val url = assertNotNull(service.detail(memberId, itemId).thumbnailUrl)
        assertEquals(listOf(url), thumbnailUrls())
    }

    @Test
    fun `정리 중이거나 지웠거나 다른 회원의 저장물은 세지 않는다`() {
        repeat(3) { put(Category.PLACE) }
        repeat(4) {
            put(category = null, status = ProcessStatus.PENDING)
            put(Category.DESIGN, status = ProcessStatus.PROCESSING)
            put(Category.DESIGN, deletedAt = NOW)
            put(Category.DESIGN, owner = memberId + 1)
        }

        assertEquals(Category.PLACE to 3L, categoryAndCount())
    }

    @Test
    fun `분류가 5분을 넘겨 현황이 기타로 세는 저장물은 개수와 썸네일에서 뺀다`() {
        repeat(3) { put(Category.PLACE, "https://a.b/kept") }
        val fallen = put(Category.PLACE, "https://a.b/fallen", NOW, ProcessStatus.FAILED, memo = "메모")
        val job = jobs.create(ProcessingJob.create(fallen, JobType.ANALYZE, JobReason.MEMO_CLASSIFY, NOW))!!
        jobs.start(job.id!!, NOW, NOW)
        assertEquals(Category.PLACE to 4L, categoryAndCount())

        clock.advance(Duration.ofMinutes(5))

        assertEquals(Category.PLACE to 3L, categoryAndCount())
        assertEquals(List(3) { "https://a.b/kept" }, thumbnailUrls())
        assertEquals(3, service.summary(memberId).categories.single { it.category == Category.PLACE }.count)
    }

    @Test
    fun `외부 AI 전송 동의를 철회한 회원도 받는다`() {
        val withdrawn = members.save(aiTransferWithdrawnMember()).id!!
        repeat(3) { put(Category.PLACE, owner = withdrawn) }

        assertEquals(Category.PLACE to 3L, categoryAndCount(withdrawn))
    }

    @Test
    fun `복사해 둔 썸네일이 있는 저장물은 현황 카테고리와 인사이트에 그 파일을 여는 주소를 준다`() {
        repeat(2) { put(Category.PLACE) }
        val key = ImageKey.create(ImageFolder.THUMBNAIL)
        items.put(
            savedItem(
                memberId = memberId,
                ogImageUrl = null,
                category = Category.PLACE,
                createdAt = NOW,
                thumbnailKey = key,
            ),
        )

        val url = FakeImageStorage().viewUrl(key)
        assertEquals(listOf(url), thumbnailUrls())
        assertEquals(url, service.summary(memberId).categories.single { it.category == Category.PLACE }.thumbnailUrl)
    }

    private fun categoryAndCount(id: Long = memberId) = service.insight(id)?.let { it.category to it.count }

    private fun thumbnailUrls() = service.insight(memberId)?.thumbnailUrls

    private fun put(
        category: Category?,
        ogImageUrl: String? = null,
        savedAt: Instant = NOW.minusSeconds(60),
        status: ProcessStatus = ProcessStatus.DONE,
        memo: String? = null,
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

    companion object {
        private val NOW = Instant.parse("2026-12-12T03:00:00Z")
    }
}
