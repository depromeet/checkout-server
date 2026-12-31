package com.depromeet.checkout.infra.storage.postgresql.item

import com.depromeet.checkout.core.image.ImageFolder
import com.depromeet.checkout.core.image.ImageKey
import com.depromeet.checkout.core.item.AnalysisResult
import com.depromeet.checkout.core.item.Category
import com.depromeet.checkout.core.item.CategorySource
import com.depromeet.checkout.core.item.FakeSavedItemRepository
import com.depromeet.checkout.core.item.ItemCard
import com.depromeet.checkout.core.item.ItemCursor
import com.depromeet.checkout.core.item.ItemFilter
import com.depromeet.checkout.core.item.ItemImage
import com.depromeet.checkout.core.item.ItemListCondition
import com.depromeet.checkout.core.item.ItemType
import com.depromeet.checkout.core.item.ProcessStatus
import com.depromeet.checkout.core.item.SavedItem
import com.depromeet.checkout.core.item.SavedItemRepository
import com.depromeet.checkout.core.link.CollectLevel
import com.depromeet.checkout.core.link.Platform
import com.depromeet.checkout.infra.storage.postgresql.StorageTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** 컬렉션 조회(S-1 · S-2) 쿼리. 컬렉션 기준(정리 완료, 카테고리가 있는 정리 실패) · 지우지 않음 · 내 것 기준과 순서 · 이어 받기를 본다. */
class JpaSavedItemCollectionTest : StorageTest() {
    @Autowired
    private lateinit var savedItemRepository: SavedItemRepository

    private var sequence = 0

    @Test
    fun `컬렉션에는 정리가 끝났거나 카테고리가 생긴 정리 실패인, 지우지 않은 내 저장물만 들어간다`() {
        val done = item()
        item(status = ProcessStatus.PENDING)
        item(status = ProcessStatus.PROCESSING)
        item(status = ProcessStatus.FAILED)
        item(deleted = true)
        item(memberId = OTHER_MEMBER)

        val cards = savedItemRepository.findCards(MEMBER, ItemFilter.ALL, after = null, limit = 50)

        assertEquals(listOf(done), cards.ids())
    }

    @Test
    fun `카테고리를 정하지 못하고 정리가 끝난 저장물도 컬렉션 목록에 들어간다`() {
        val id = item(status = ProcessStatus.PENDING)

        finishWithoutCategory(id)

        val cards = savedItemRepository.findCards(MEMBER, ItemFilter.ALL, after = null, limit = 50)
        assertEquals(listOf(id), cards.ids())
    }

    @Test
    fun `목록은 저장한 시각이 최근인 것부터이고 같은 시각이면 ID 가 큰 것부터다`() {
        val oldest = item(savedAt = NOW)
        val first = item(savedAt = NOW.plusSeconds(10))
        val second = item(savedAt = NOW.plusSeconds(10))

        val cards = savedItemRepository.findCards(MEMBER, ItemFilter.ALL, after = null, limit = 50)

        assertEquals(listOf(second, first, oldest), cards.ids())
    }

    @Test
    fun `미확인 목록은 원문을 연 저장물을 뺀다`() {
        val unconfirmed = item()
        item(confirmed = true)

        val cards = savedItemRepository.findCards(MEMBER, ItemFilter.UNCONFIRMED, after = null, limit = 50)

        assertEquals(listOf(unconfirmed), cards.ids())
    }

    @Test
    fun `북마크 목록은 북마크한 시각이 아니라 저장한 시각 순이다`() {
        val older = item(savedAt = NOW, bookmarkedAt = NOW.plusSeconds(100))
        val newer = item(savedAt = NOW.plusSeconds(10), bookmarkedAt = NOW.plusSeconds(20))
        item(savedAt = NOW.plusSeconds(30))

        val cards = savedItemRepository.findCards(MEMBER, ItemFilter.BOOKMARKED, after = null, limit = 50)

        assertEquals(listOf(newer, older), cards.ids())
    }

    @Test
    fun `커서를 주면 그 카드보다 오래된 것부터 준다`() {
        val ids = (0L..4).map { item(savedAt = NOW.plusSeconds(it)) }.reversed()
        val firstPage = savedItemRepository.findCards(MEMBER, ItemFilter.ALL, after = null, limit = 2)

        val secondPage = savedItemRepository.findCards(MEMBER, ItemFilter.ALL, firstPage.last().cursor(), limit = 2)

        assertEquals(ids.subList(2, 4), secondPage.ids())
    }

    @Test
    fun `커서가 받는 범위의 양 끝이어도 조회가 DB 에서 거절되지 않는다`() {
        val id = item(savedAt = NOW)

        val afterMax = savedItemRepository.findCards(MEMBER, ItemFilter.ALL, ItemCursor(MAX_CURSOR_AT, 1), limit = 50)
        val afterMin = savedItemRepository.findCards(MEMBER, ItemFilter.ALL, ItemCursor(MIN_CURSOR_AT, 1), limit = 50)

        assertEquals(listOf(id), afterMax.ids())
        assertEquals(emptyList(), afterMin.ids())
    }

    @Test
    fun `이어 받는 사이 저장 삭제 확인 북마크 해제가 있어도 남은 카드를 겹치거나 건너뛰지 않고 준다`() {
        val ids = (0L..5).map { item(savedAt = NOW.plusSeconds(it), bookmarkedAt = NOW) }.reversed()
        val firstPage = savedItemRepository.findCards(MEMBER, ItemFilter.BOOKMARKED, after = null, limit = 3)
        item(savedAt = NOW.plusSeconds(100), bookmarkedAt = NOW)
        markDeleted(ids[0])
        markConfirmed(ids[1])
        unbookmark(ids[2])

        val secondPage = savedItemRepository.findCards(MEMBER, ItemFilter.BOOKMARKED, firstPage.last().cursor(), 3)

        assertEquals(ids.subList(0, 3), firstPage.ids())
        assertEquals(ids.subList(3, 6), secondPage.ids())
    }

    @Test
    fun `저장한 시각이 같은 카드가 페이지 경계에 걸려도 겹치거나 건너뛰지 않고 이어 준다`() {
        val older = item(savedAt = NOW)
        val sameTime = (1..3).map { item(savedAt = NOW.plusSeconds(10)) }.reversed()

        val firstPage = savedItemRepository.findCards(MEMBER, ItemFilter.ALL, after = null, limit = 2)
        val secondPage = savedItemRepository.findCards(MEMBER, ItemFilter.ALL, firstPage.last().cursor(), limit = 2)

        assertEquals(sameTime.subList(0, 2), firstPage.ids())
        assertEquals(listOf(sameTime[2], older), secondPage.ids())
    }

    @Test
    fun `필터마다 컬렉션 기준으로 개수를 센다`() {
        item(confirmed = true, bookmarkedAt = NOW)
        item()
        item()
        item(status = ProcessStatus.PENDING)
        item(deleted = true, bookmarkedAt = NOW)

        assertEquals(3, savedItemRepository.countCards(MEMBER, ItemFilter.ALL))
        assertEquals(2, savedItemRepository.countCards(MEMBER, ItemFilter.UNCONFIRMED))
        assertEquals(1, savedItemRepository.countCards(MEMBER, ItemFilter.BOOKMARKED))
    }

    @Test
    fun `카드는 저장물의 제목 썸네일 플랫폼 메모 확인 북마크를 담는다`() {
        val id = item(
            title = "브런치",
            ogImageUrl = "https://img.example.com/1.png",
            platform = Platform.YOUTUBE,
            memo = "주말",
            confirmed = true,
            bookmarkedAt = NOW,
        )

        val card = savedItemRepository.findCards(MEMBER, ItemFilter.ALL, after = null, limit = 1).single()

        assertEquals(
            ItemCard(
                itemId = id,
                title = "브런치",
                thumbnailUrl = "https://img.example.com/1.png",
                platform = Platform.YOUTUBE,
                savedAt = NOW,
                memo = "주말",
                confirmed = true,
                bookmarked = true,
                originalUrl = "https://blog.example.com/1",
                // 화면 이름은 저장소가 아니라 서비스가 채운다.
                platformName = null,
                category = null,
                processStatus = ProcessStatus.DONE,
            ),
            card,
        )
    }

    @Test
    fun `현황은 컬렉션 기준의 개수와 최근 저장물과 가장 최근 미확인 저장 시각을 준다`() {
        val confirmed = item(savedAt = NOW.plusSeconds(5), confirmed = true, bookmarkedAt = NOW)
        val ids = (0L..3).map { item(savedAt = NOW.plusSeconds(it)) }.reversed()
        item(savedAt = NOW.plusSeconds(10), status = ProcessStatus.PROCESSING)
        item(savedAt = NOW.plusSeconds(10), deleted = true)

        val summary = savedItemRepository.findCollectionSummary(MEMBER, recentLimit = 4)

        assertEquals(5, summary.totalCount)
        assertEquals(4, summary.unconfirmedCount)
        assertEquals(1, summary.bookmarkedCount)
        assertEquals(listOf(confirmed) + ids.subList(0, 3), summary.recent.ids())
        assertEquals(NOW.plusSeconds(3), summary.unconfirmedLastSavedAt)
    }

    @Test
    fun `미확인 썸네일은 최근 미확인 저장물에 썸네일이 없으면 그 앞의 썸네일 있는 저장물에서 고른다`() {
        item(savedAt = NOW, ogImageUrl = "https://img.example.com/old.png")
        item(savedAt = NOW.plusSeconds(1), ogImageUrl = "https://img.example.com/third.png")
        item(savedAt = NOW.plusSeconds(2), ogImageUrl = null)
        item(savedAt = NOW.plusSeconds(3), ogImageUrl = null)

        val summary = savedItemRepository.findCollectionSummary(MEMBER, recentLimit = 4)

        assertEquals("https://img.example.com/third.png", summary.unconfirmedThumbnailUrl)
    }

    @Test
    fun `미확인 썸네일은 ID 순서가 아니라 저장한 시각이 최근인 것에서 고른다`() {
        item(savedAt = NOW.plusSeconds(1), ogImageUrl = "https://img.example.com/newer.png")
        item(savedAt = NOW, ogImageUrl = "https://img.example.com/older.png")

        val summary = savedItemRepository.findCollectionSummary(MEMBER, recentLimit = 4)

        assertEquals("https://img.example.com/newer.png", summary.unconfirmedThumbnailUrl)
    }

    @Test
    fun `저장한 시각이 같으면 미확인 썸네일은 ID 가 큰 저장물에서 고른다`() {
        item(savedAt = NOW, ogImageUrl = "https://img.example.com/first.png")
        item(savedAt = NOW, ogImageUrl = "https://img.example.com/second.png")

        val summary = savedItemRepository.findCollectionSummary(MEMBER, recentLimit = 4)

        assertEquals("https://img.example.com/second.png", summary.unconfirmedThumbnailUrl)
    }

    @Test
    fun `미확인 저장 시각은 썸네일 여부와 상관없이 가장 최근 미확인 저장 시각이다`() {
        item(savedAt = NOW, ogImageUrl = "https://img.example.com/1.png")
        item(savedAt = NOW.plusSeconds(1), ogImageUrl = null)

        val summary = savedItemRepository.findCollectionSummary(MEMBER, recentLimit = 4)

        assertEquals(NOW.plusSeconds(1), summary.unconfirmedLastSavedAt)
    }

    @Test
    fun `미확인 썸네일은 빈 주소를 썸네일 없음으로 본다`() {
        item(savedAt = NOW, ogImageUrl = "https://img.example.com/1.png")
        item(savedAt = NOW.plusSeconds(1), ogImageUrl = "")
        item(savedAt = NOW.plusSeconds(2), ogImageUrl = "  ")

        val summary = savedItemRepository.findCollectionSummary(MEMBER, recentLimit = 4)

        assertEquals("https://img.example.com/1.png", summary.unconfirmedThumbnailUrl)
    }

    @Test
    fun `썸네일 있는 미확인 저장물이 없으면 미확인 썸네일은 null 이다`() {
        item(savedAt = NOW, ogImageUrl = null)
        item(savedAt = NOW.plusSeconds(1), ogImageUrl = "https://img.example.com/confirmed.png", confirmed = true)
        item(savedAt = NOW.plusSeconds(2), ogImageUrl = "https://img.example.com/deleted.png", deleted = true)
        item(
            savedAt = NOW.plusSeconds(3),
            ogImageUrl = "https://img.example.com/pending.png",
            status = ProcessStatus.PENDING,
        )
        item(savedAt = NOW.plusSeconds(4), ogImageUrl = "https://img.example.com/other.png", memberId = OTHER_MEMBER)

        val summary = savedItemRepository.findCollectionSummary(MEMBER, recentLimit = 4)

        assertEquals(1, summary.unconfirmedCount)
        assertNull(summary.unconfirmedThumbnailUrl)
    }

    @Test
    fun `컬렉션 저장물이 없으면 현황은 모두 0 이고 목록은 비어 있다`() {
        item(status = ProcessStatus.PENDING)

        val summary = savedItemRepository.findCollectionSummary(MEMBER, recentLimit = 4)

        assertEquals(0, summary.totalCount)
        assertEquals(0, summary.unconfirmedCount)
        assertEquals(0, summary.bookmarkedCount)
        assertEquals(emptyList(), summary.recent)
        assertNull(summary.unconfirmedLastSavedAt)
        assertNull(summary.unconfirmedThumbnailUrl)
    }

    @Test
    fun `삭제한 저장물은 현황과 목록과 개수에서 빠진다`() {
        val kept = item(bookmarkedAt = NOW, ogImageUrl = "https://img.example.com/kept.png")
        val removed = item(
            savedAt = NOW.plusSeconds(1),
            bookmarkedAt = NOW,
            ogImageUrl = "https://img.example.com/removed.png",
        )

        savedItemRepository.delete(removed, NOW.plusSeconds(2))

        val summary = savedItemRepository.findCollectionSummary(MEMBER, recentLimit = 4)
        assertEquals(1, summary.totalCount)
        assertEquals(1, summary.unconfirmedCount)
        assertEquals(1, summary.bookmarkedCount)
        assertEquals(listOf(kept), summary.recent.ids())
        assertEquals(NOW, summary.unconfirmedLastSavedAt)
        assertEquals("https://img.example.com/kept.png", summary.unconfirmedThumbnailUrl)
        for (filter in ItemFilter.entries) {
            assertEquals(listOf(kept), savedItemRepository.findCards(MEMBER, filter, after = null, limit = 50).ids())
            assertEquals(1, savedItemRepository.countCards(MEMBER, filter))
        }
    }

    @Test
    fun `카테고리가 생긴 정리 실패 저장물은 현황과 목록과 개수에 들어간다`() {
        val done = item(ogImageUrl = "https://img.example.com/done.png")
        val chosen = item(
            savedAt = NOW.plusSeconds(1),
            status = ProcessStatus.FAILED,
            ogImageUrl = "https://img.example.com/failed.png",
        )
        item(
            savedAt = NOW.plusSeconds(2),
            status = ProcessStatus.FAILED,
            ogImageUrl = "https://img.example.com/none.png",
        )
        savedItemRepository.changeCategory(chosen, Category.PLACE, NOW.plusSeconds(3))

        val summary = savedItemRepository.findCollectionSummary(MEMBER, recentLimit = 4)

        assertEquals(2, summary.totalCount)
        assertEquals(2, summary.unconfirmedCount)
        assertEquals(listOf(chosen, done), summary.recent.ids())
        assertEquals(NOW.plusSeconds(1), summary.unconfirmedLastSavedAt)
        assertEquals("https://img.example.com/failed.png", summary.unconfirmedThumbnailUrl)
        for (filter in listOf(ItemFilter.ALL, ItemFilter.UNCONFIRMED)) {
            assertEquals(
                listOf(chosen, done),
                savedItemRepository.findCards(MEMBER, filter, after = null, limit = 50).ids(),
            )
            assertEquals(2, savedItemRepository.countCards(MEMBER, filter))
        }
    }

    @Test
    fun `정리가 끝나지 않은 저장물도 보면 현황의 모든 값이 정리 전 정리 중 카테고리 없는 정리 실패를 함께 본다`() {
        val done = item(savedAt = NOW)
        val failed = item(savedAt = NOW.plusSeconds(1), status = ProcessStatus.FAILED, bookmarkedAt = NOW)
        val pending = item(savedAt = NOW.plusSeconds(2), status = ProcessStatus.PENDING, ogImageUrl = "https://a.b/p")
        val processing = item(savedAt = NOW.plusSeconds(3), status = ProcessStatus.PROCESSING)
        item(savedAt = NOW.plusSeconds(4), status = ProcessStatus.PENDING, deleted = true)
        item(savedAt = NOW.plusSeconds(4), status = ProcessStatus.PENDING, memberId = OTHER_MEMBER)

        val summary = savedItemRepository.findCollectionSummary(MEMBER, recentLimit = 4, includeUnfinished = true)

        assertEquals(4, summary.totalCount)
        assertEquals(4, summary.unconfirmedCount)
        assertEquals(1, summary.bookmarkedCount)
        assertEquals(listOf(processing, pending, failed, done), summary.recent.ids())
        assertEquals(NOW.plusSeconds(3), summary.unconfirmedLastSavedAt)
        assertEquals("https://a.b/p", summary.unconfirmedThumbnailUrl)
    }

    @Test
    fun `첫 페이지와 이어 받기와 개수는 필터마다 SavedItem 의 컬렉션 기준과 같은 저장물을 본다`() {
        for (status in ProcessStatus.entries) {
            for (category in listOf(null, Category.PLACE)) {
                item(status = status, category = category)
                item(status = status, category = category, confirmed = true)
                item(status = status, category = category, bookmarkedAt = NOW)
                item(status = status, category = category, bookmarkedAt = NOW, deleted = true)
                item(status = status, category = category, bookmarkedAt = NOW, memberId = OTHER_MEMBER)
            }
        }
        val beforeAll = ItemCursor(NOW, Long.MAX_VALUE)

        for (includeUnfinished in listOf(false, true)) {
            for (filter in ItemFilter.entries) {
                val expected = collectedIds(filter, includeUnfinished)
                val condition = ItemListCondition(includeUnfinished)
                val first = savedItemRepository.findCards(MEMBER, filter, after = null, limit = 50, condition)
                val next = savedItemRepository.findCards(MEMBER, filter, beforeAll, limit = 50, condition)
                assertEquals(expected, first.ids())
                assertEquals(expected, next.ids())
                assertEquals(
                    expected.size.toLong(),
                    savedItemRepository.countCards(MEMBER, filter, condition),
                )
            }
        }
    }

    @Test
    fun `카테고리로 거르면 정리가 끝났거나 실패한 그 카테고리의 저장물만 준다`() {
        val done = item(category = Category.PLACE)
        val failed = item(category = Category.PLACE, status = ProcessStatus.FAILED)
        item(category = Category.PLACE, status = ProcessStatus.PROCESSING)
        item(category = Category.DESIGN)
        item(category = null)

        val condition = ItemListCondition(includeUnfinished = true, category = Category.PLACE)

        assertEquals(listOf(failed, done), cards(condition).ids())
        assertEquals(2, savedItemRepository.countCards(MEMBER, ItemFilter.ALL, condition))
    }

    @Test
    fun `종류로 거르면 링크나 이미지만 준다`() {
        val link = item()
        val image = item(image = true)

        assertEquals(listOf(link), cards(ItemListCondition(itemType = ItemType.LINK)).ids())
        assertEquals(listOf(image), cards(ItemListCondition(itemType = ItemType.IMAGE)).ids())
    }

    @Test
    fun `확인 여부로 거르면 미확인이나 확인한 것만 준다`() {
        val unconfirmed = item()
        val confirmed = item(confirmed = true)

        assertEquals(listOf(unconfirmed), cards(ItemListCondition(confirmed = false)).ids())
        assertEquals(listOf(confirmed), cards(ItemListCondition(confirmed = true)).ids())
    }

    @Test
    fun `기타로 볼 저장물은 저장된 카테고리 목록에서 빠지고 컬렉션에 들어갈 때만 기타 목록에 들어간다`() {
        val etc = item(category = Category.ETC)
        val place = item(category = Category.PLACE)
        val fallenPlace = item(category = Category.PLACE)
        val fallenFailed = item(category = null, status = ProcessStatus.FAILED)
        val fallen = setOf(fallenPlace, fallenFailed)

        assertEquals(listOf(place), cards(ItemListCondition(category = Category.PLACE), fallen).ids())
        assertEquals(listOf(fallenPlace, etc), cards(ItemListCondition(category = Category.ETC), fallen).ids())
        assertEquals(
            listOf(fallenFailed, fallenPlace, etc),
            cards(ItemListCondition(includeUnfinished = true, category = Category.ETC), fallen).ids(),
        )
    }

    @Test
    fun `모든 조건 조합에서 첫 페이지와 이어 받기와 개수가 가짜 구현과 같다`() {
        val fake = FakeSavedItemRepository()
        val ids = ProcessStatus.entries.flatMap { status ->
            listOf(null, Category.PLACE, Category.ETC).flatMap { category ->
                listOf(false, true).flatMap { image ->
                    listOf(false, true).flatMap { confirmed ->
                        listOf(null, NOW).map { bookmarkedAt ->
                            item(
                                status = status,
                                category = category,
                                image = image,
                                confirmed = confirmed,
                                bookmarkedAt = bookmarkedAt,
                            )
                        }
                    }
                }
            }
        } + item(category = Category.PLACE, deleted = true) + item(category = Category.PLACE, memberId = OTHER_MEMBER)
        ids.forEach { fake.put(savedItemRepository.findById(it)!!) }
        val fallen = ids.filterIndexed { index, _ -> index % 5 == 0 }.toSet()
        val middle = ItemCursor(NOW, ids[ids.size / 2])

        for (filter in ItemFilter.entries) {
            for (condition in conditions()) {
                val message = "$filter $condition"
                for (after in listOf(null, middle)) {
                    assertEquals(
                        fake.findCards(MEMBER, filter, after, limit = 100, condition, fallen).ids(),
                        savedItemRepository.findCards(MEMBER, filter, after, limit = 100, condition, fallen).ids(),
                        message,
                    )
                }
                assertEquals(
                    fake.countCards(MEMBER, filter, condition, fallen),
                    savedItemRepository.countCards(MEMBER, filter, condition, fallen),
                    message,
                )
            }
        }
    }

    @Test
    fun `카테고리마다 지우지 않은 내 저장물을 세고 정리 중이거나 카테고리가 없으면 세지 않는다`() {
        repeat(2) { item(category = Category.PLACE) }
        item(category = Category.PLACE, status = ProcessStatus.FAILED)
        item(category = Category.DESIGN)
        item(category = null)
        item(category = Category.PLACE, status = ProcessStatus.PENDING)
        item(category = Category.PLACE, status = ProcessStatus.PROCESSING)
        item(category = Category.PLACE, deleted = true)
        item(category = Category.PLACE, memberId = OTHER_MEMBER)

        val found = savedItemRepository.findCategoryCounts(MEMBER, except = emptySet())

        assertEquals(mapOf(Category.PLACE to 3L, Category.DESIGN to 1L), found.associate { it.category to it.count })
    }

    @Test
    fun `카테고리의 썸네일은 썸네일이 있는 가장 최근 저장물의 것이고 같은 시각이면 ID 가 큰 것이다`() {
        item(category = Category.PLACE, savedAt = NOW.plusSeconds(1), ogImageUrl = "https://a.b/first")
        item(category = Category.PLACE, savedAt = NOW.plusSeconds(1), ogImageUrl = "https://a.b/second")
        item(category = Category.PLACE, savedAt = NOW, ogImageUrl = "https://a.b/old")
        item(category = Category.PLACE, savedAt = NOW.plusSeconds(2), ogImageUrl = " ")
        item(category = Category.PLACE, savedAt = NOW.plusSeconds(3), ogImageUrl = null)
        item(category = Category.DESIGN, ogImageUrl = "")

        val found = savedItemRepository.findCategoryCounts(MEMBER, except = emptySet()).associateBy { it.category }

        assertEquals("https://a.b/second", found.getValue(Category.PLACE).latestWithThumbnail?.ogImageUrl)
        assertNull(found.getValue(Category.DESIGN).latestWithThumbnail)
    }

    @Test
    fun `카테고리 개수와 썸네일에서 뺄 저장물을 뺀다`() {
        item(category = Category.PLACE, ogImageUrl = "https://a.b/old")
        val excepted = item(category = Category.PLACE, savedAt = NOW.plusSeconds(1), ogImageUrl = "https://a.b/new")

        val found = savedItemRepository.findCategoryCounts(MEMBER, except = setOf(excepted)).single()

        assertEquals(1, found.count)
        assertEquals("https://a.b/old", found.latestWithThumbnail?.ogImageUrl)
    }

    @Test
    fun `기준 시각부터 저장한 카테고리별 개수는 정확히 기준 시각에 저장한 것까지 센다`() {
        item(category = Category.PLACE, savedAt = NOW)
        item(category = Category.PLACE, savedAt = NOW.plusSeconds(1))
        item(category = Category.PLACE, savedAt = NOW.minusMillis(1))
        item(category = Category.DESIGN, savedAt = NOW.minusSeconds(1))

        val counts = savedItemRepository.countByCategorySince(MEMBER, since = NOW, except = emptySet())

        assertEquals(mapOf(Category.PLACE to 2L), counts)
    }

    @Test
    fun `기준 시각부터 저장한 카테고리별 개수는 현황의 카테고리 개수와 같은 기준으로 센다`() {
        repeat(2) { item(category = Category.PLACE) }
        item(category = Category.PLACE, status = ProcessStatus.FAILED)
        item(category = Category.ETC)
        val excepted = item(category = Category.PLACE)
        item(category = null)
        item(category = Category.PLACE, status = ProcessStatus.PENDING)
        item(category = Category.PLACE, status = ProcessStatus.PROCESSING)
        item(category = Category.PLACE, deleted = true)
        item(category = Category.PLACE, memberId = OTHER_MEMBER)

        val counts = savedItemRepository.countByCategorySince(MEMBER, since = NOW, except = setOf(excepted))

        assertEquals(mapOf(Category.PLACE to 3L, Category.ETC to 1L), counts)
        val summary = savedItemRepository.findCategoryCounts(MEMBER, except = setOf(excepted))
        assertEquals(summary.associate { it.category to it.count }, counts)
    }

    @Test
    fun `카테고리의 최근 썸네일은 썸네일이 있는 것만 최근 저장순이고 같은 시각이면 ID 가 큰 것부터 정한 개수까지다`() {
        item(category = Category.PLACE, savedAt = NOW, ogImageUrl = "https://a.b/4")
        item(category = Category.PLACE, savedAt = NOW.plusSeconds(1), ogImageUrl = "https://a.b/3")
        item(category = Category.PLACE, savedAt = NOW.plusSeconds(1), ogImageUrl = "https://a.b/2")
        item(category = Category.PLACE, savedAt = NOW.plusSeconds(2), ogImageUrl = "https://a.b/1")
        item(category = Category.PLACE, savedAt = NOW.plusSeconds(3), ogImageUrl = null)
        item(category = Category.PLACE, savedAt = NOW.plusSeconds(3), ogImageUrl = " ")

        val found = recentWithThumbnail(limit = 3)

        assertEquals(listOf("https://a.b/1", "https://a.b/2", "https://a.b/3"), found.map { it.ogImageUrl })
    }

    @Test
    fun `카테고리의 최근 썸네일에는 기준 시각부터 센 그 카테고리의 저장물 것만 나온다`() {
        val url = "https://a.b/image"
        val onTime = item(category = Category.PLACE, savedAt = NOW, ogImageUrl = url)
        val failed = item(category = Category.PLACE, status = ProcessStatus.FAILED, ogImageUrl = url)
        val excepted = item(category = Category.PLACE, ogImageUrl = url)
        item(category = Category.PLACE, savedAt = NOW.minusMillis(1), ogImageUrl = url)
        item(category = Category.DESIGN, ogImageUrl = url)
        item(category = Category.PLACE, status = ProcessStatus.PROCESSING, ogImageUrl = url)
        item(category = Category.PLACE, deleted = true, ogImageUrl = url)
        item(category = Category.PLACE, memberId = OTHER_MEMBER, ogImageUrl = url)

        val found = recentWithThumbnail(except = setOf(excepted), limit = 10)

        assertEquals(listOf(failed, onTime), found.map { it.id })
    }

    @Test
    fun `현황의 정리 중인 개수는 정리 전과 정리 중인 저장물 수다`() {
        item(status = ProcessStatus.PENDING)
        item(status = ProcessStatus.PROCESSING)
        item(status = ProcessStatus.FAILED)
        item()
        item(status = ProcessStatus.PENDING, deleted = true)
        item(status = ProcessStatus.PENDING, memberId = OTHER_MEMBER)

        assertEquals(2, savedItemRepository.findCollectionSummary(MEMBER, recentLimit = 4).inProgressCount)
    }

    @Test
    fun `카테고리의 썸네일은 복사해 둔 썸네일도 보고 제목이 없어 복사가 끝나지 않은 것은 뺀다`() {
        val copied = item(category = Category.PLACE, ogImageUrl = null)
        val copying = item(category = Category.PLACE, savedAt = NOW.plusSeconds(1), title = null, ogImageUrl = null)
        listOf(copied, copying).forEach {
            savedItemRepository.assignThumbnailKey(it, ImageKey.create(ImageFolder.THUMBNAIL))
        }

        val found = savedItemRepository.findCategoryCounts(MEMBER, except = emptySet()).single()

        assertEquals(copied, found.latestWithThumbnail?.id)
        assertEquals(listOf(copied), recentWithThumbnail(limit = 3).map { it.id })
    }

    private fun recentWithThumbnail(except: Set<Long> = emptySet(), limit: Int) =
        savedItemRepository.findRecentWithThumbnail(MEMBER, Category.PLACE, since = NOW, except, limit)

    /** 지우지 않은 내 저장물 중 도메인 판정([SavedItem.isInCollection])과 [filter] 에 맞는 것. 저장한 시각이 모두 같아 ID 내림차순이다. */
    private fun collectedIds(filter: ItemFilter, includeUnfinished: Boolean): List<Long> =
        jdbcTemplate.queryForList("select id from saved_item order by id desc", Long::class.java)
            .mapNotNull { savedItemRepository.findById(it!!) }
            .filter { it.isOwnedBy(MEMBER) && it.isAlive() && it.isInCollection(includeUnfinished) }
            .filter {
                when (filter) {
                    ItemFilter.ALL -> true
                    ItemFilter.UNCONFIRMED -> it.confirmedAt == null
                    ItemFilter.BOOKMARKED -> it.bookmarkedAt != null
                }
            }
            .map { it.id!! }

    private fun cards(condition: ItemListCondition, fallenToEtc: Set<Long> = emptySet()) =
        savedItemRepository.findCards(MEMBER, ItemFilter.ALL, after = null, limit = 50, condition, fallenToEtc)

    private fun conditions(): List<ItemListCondition> = listOf(false, true).flatMap { includeUnfinished ->
        listOf(null, Category.PLACE, Category.ETC, Category.DESIGN).flatMap { category ->
            (listOf(null) + ItemType.entries).flatMap { itemType ->
                listOf(null, false, true).map { ItemListCondition(includeUnfinished, category, itemType, it) }
            }
        }
    }

    private fun item(
        memberId: Long = MEMBER,
        savedAt: Instant = NOW,
        status: ProcessStatus = ProcessStatus.DONE,
        category: Category? = null,
        title: String? = "제목",
        ogImageUrl: String? = null,
        platform: Platform = Platform.BLOG,
        memo: String? = null,
        confirmed: Boolean = false,
        bookmarkedAt: Instant? = null,
        deleted: Boolean = false,
        image: Boolean = false,
    ): Long {
        val number = ++sequence
        val hash = number.toString(16).padStart(64, '0')
        val new = if (image) {
            val imageId = UUID.randomUUID()
            savedItemRepository.insertImage(
                ItemImage(imageId, memberId, ImageKey.create(ImageFolder.PHOTO), hash, savedAt),
            )
            SavedItem.createImage(memberId, imageId, memo, savedAt)
        } else {
            SavedItem.create(
                memberId = memberId,
                originalUrl = "https://blog.example.com/$number",
                normalizedUrl = "https://blog.example.com/$number",
                normalizedUrlHash = hash,
                platform = platform,
                collectLevel = CollectLevel.AUTO,
                memo = memo,
                now = savedAt,
            )
        }
        val id = savedItemRepository.insert(new).id
        jdbcTemplate.update(
            """
            update saved_item set process_status = ?, category = ?, category_source = ?, title = ?, og_image_url = ?,
                confirmed_at = ?, bookmarked_at = ?
            where id = ?
            """,
            status.name,
            category?.name,
            category?.let { CategorySource.AI.name },
            title,
            ogImageUrl,
            if (confirmed) Timestamp.from(savedAt) else null,
            bookmarkedAt?.let { Timestamp.from(it) },
            id,
        )
        if (deleted) markDeleted(id)
        return id
    }

    /** 분석 작업이 LLM 을 부르지 않았을 때처럼 카테고리 없이 결과를 저장하고 정리 완료로 둔다. */
    private fun finishWithoutCategory(id: Long) {
        savedItemRepository.saveAnalysisResult(
            id = id,
            expectedVersion = 0,
            result = AnalysisResult(
                title = null,
                ogImageUrl = null,
                platform = Platform.OTHER,
                collectLevel = CollectLevel.LINK_MEMO,
                category = null,
                categorySource = null,
                summary = null,
                categoryData = null,
                promptVersion = "none",
            ),
            now = NOW,
        )
        savedItemRepository.updateProcessStatus(id, ProcessStatus.DONE, null, NOW)
    }

    private fun markDeleted(id: Long) {
        jdbcTemplate.update("update saved_item set deleted_at = ? where id = ?", Timestamp.from(NOW), id)
    }

    private fun markConfirmed(id: Long) {
        jdbcTemplate.update("update saved_item set confirmed_at = ? where id = ?", Timestamp.from(NOW), id)
    }

    private fun unbookmark(id: Long) {
        jdbcTemplate.update("update saved_item set bookmarked_at = null where id = ?", id)
    }

    private fun List<ItemCard>.ids() = map { it.itemId }

    private fun ItemCard.cursor() = ItemCursor(savedAt, itemId)

    companion object {
        private const val MEMBER = 1L
        private const val OTHER_MEMBER = 2L

        /** ItemCursor.parse 가 받는 저장 시각의 양 끝. */
        private val MIN_CURSOR_AT = Instant.parse("1970-01-01T00:00:00Z")
        private val MAX_CURSOR_AT = Instant.parse("9999-12-31T23:59:59Z")
    }
}
