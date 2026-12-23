package com.depromeet.checkout.infra.storage.postgresql.item

import com.depromeet.checkout.core.item.AnalysisResult
import com.depromeet.checkout.core.item.Category
import com.depromeet.checkout.core.item.CategorySource
import com.depromeet.checkout.core.item.ImportCounts
import com.depromeet.checkout.core.item.ImportFilter
import com.depromeet.checkout.core.item.ItemCursor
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
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** 가져오기 정리 상태 목록(I-2) · 상태 확인(I-5) 쿼리. 필터 기준, 지우지 않음 · 내 것, 순서 · 이어 받기를 본다. */
class JpaSavedItemImportTest : StorageTest() {
    @Autowired
    private lateinit var savedItemRepository: SavedItemRepository

    private var sequence = 0

    @Test
    fun `전체 목록에는 카테고리가 생겨 컬렉션에 들어간 것을 뺀 내 저장물만 들어간다`() {
        val pending = item(savedAt = NOW.plusSeconds(5), status = ProcessStatus.PENDING)
        val processing = item(savedAt = NOW.plusSeconds(4), status = ProcessStatus.PROCESSING)
        val failed = item(savedAt = NOW.plusSeconds(3), status = ProcessStatus.FAILED)
        val unclassified = item(savedAt = NOW.plusSeconds(2), status = ProcessStatus.DONE)
        item(
            savedAt = NOW.plusSeconds(1),
            status = ProcessStatus.FAILED,
            category = Category.PLACE,
            categorySource = CategorySource.USER,
        )
        item(status = ProcessStatus.DONE, category = Category.PLACE)
        item(status = ProcessStatus.PENDING, deleted = true)
        item(status = ProcessStatus.PENDING, memberId = OTHER_MEMBER)

        val items = savedItemRepository.findImportItems(MEMBER, ImportFilter.ALL, after = null, limit = 50)

        assertEquals(listOf(pending, processing, failed, unclassified), items.ids())
    }

    @Test
    fun `미분류 목록에는 정리가 끝났고 카테고리가 없는 내 저장물만 들어간다`() {
        val unclassified = item(status = ProcessStatus.DONE)
        item(status = ProcessStatus.PENDING)
        item(status = ProcessStatus.PROCESSING)
        item(status = ProcessStatus.FAILED)
        item(status = ProcessStatus.DONE, category = Category.PLACE)
        item(status = ProcessStatus.DONE, deleted = true)
        item(status = ProcessStatus.DONE, memberId = OTHER_MEMBER)

        val items = savedItemRepository.findImportItems(MEMBER, ImportFilter.UNCLASSIFIED, after = null, limit = 50)

        assertEquals(listOf(unclassified), items.ids())
    }

    @Test
    fun `두 목록의 개수를 목록과 같은 기준으로 센다`() {
        item(status = ProcessStatus.PENDING)
        item(status = ProcessStatus.PROCESSING)
        item(status = ProcessStatus.FAILED)
        item(status = ProcessStatus.DONE)
        item(status = ProcessStatus.DONE)
        item(status = ProcessStatus.FAILED, category = Category.ETC, categorySource = CategorySource.AI)
        item(status = ProcessStatus.DONE, category = Category.PLACE)
        item(status = ProcessStatus.DONE, deleted = true)
        item(status = ProcessStatus.DONE, memberId = OTHER_MEMBER)

        val counts = savedItemRepository.countImportItems(MEMBER)

        assertEquals(ImportCounts(all = 5, unclassified = 2), counts)
    }

    @Test
    fun `카테고리를 정하지 못하고 정리가 끝난 저장물은 미분류 목록에 들어간다`() {
        val id = item(status = ProcessStatus.PENDING)

        finishWithoutCategory(id)

        val items = savedItemRepository.findImportItems(MEMBER, ImportFilter.UNCLASSIFIED, after = null, limit = 50)
        assertEquals(listOf(id), items.ids())
        assertNull(items.single().category)
    }

    @Test
    fun `목록은 저장한 시각이 최근인 것부터이고 같은 시각이면 ID 가 큰 것부터다`() {
        val oldest = item(savedAt = NOW)
        val first = item(savedAt = NOW.plusSeconds(10))
        val second = item(savedAt = NOW.plusSeconds(10))

        val items = savedItemRepository.findImportItems(MEMBER, ImportFilter.ALL, after = null, limit = 50)

        assertEquals(listOf(second, first, oldest), items.ids())
    }

    @Test
    fun `커서가 받는 범위의 양 끝이어도 조회가 DB 에서 거절되지 않는다`() {
        val id = item(savedAt = NOW)

        val afterMax = savedItemRepository.findImportItems(
            MEMBER,
            ImportFilter.ALL,
            ItemCursor(MAX_CURSOR_AT, 1),
            limit = 50,
        )
        val afterMin = savedItemRepository.findImportItems(
            MEMBER,
            ImportFilter.ALL,
            ItemCursor(MIN_CURSOR_AT, 1),
            limit = 50,
        )

        assertEquals(listOf(id), afterMax.ids())
        assertEquals(emptyList(), afterMin.ids())
    }

    @Test
    fun `이어 받는 사이 저장과 정리 완료가 있어도 남은 카드를 겹치거나 건너뛰지 않고 준다`() {
        val ids = (0L..4).map { item(savedAt = NOW.plusSeconds(it)) }.reversed()
        val firstPage = savedItemRepository.findImportItems(MEMBER, ImportFilter.ALL, after = null, limit = 2)
        item(savedAt = NOW.plusSeconds(100))
        classify(ids[1])

        val secondPage = savedItemRepository.findImportItems(
            MEMBER,
            ImportFilter.ALL,
            firstPage.last().cursor(),
            limit = 2,
        )

        assertEquals(ids.subList(0, 2), firstPage.ids())
        assertEquals(ids.subList(2, 4), secondPage.ids())
    }

    @Test
    fun `저장한 시각이 같은 저장물이 페이지 경계에 걸려도 겹치거나 건너뛰지 않고 이어 준다`() {
        val older = item(savedAt = NOW)
        val sameTime = (1..3).map { item(savedAt = NOW.plusSeconds(10)) }.reversed()

        val firstPage = savedItemRepository.findImportItems(MEMBER, ImportFilter.ALL, after = null, limit = 2)
        val secondPage = savedItemRepository.findImportItems(
            MEMBER,
            ImportFilter.ALL,
            firstPage.last().cursor(),
            limit = 2,
        )

        assertEquals(sameTime.subList(0, 2), firstPage.ids())
        assertEquals(listOf(sameTime[2], older), secondPage.ids())
    }

    @Test
    fun `ID 로 찾으면 지우지 않은 내 저장물만 상태와 관계없이 준다`() {
        val pending = item(status = ProcessStatus.PENDING)
        val classified = item(status = ProcessStatus.DONE, category = Category.PLACE)
        val deleted = item(deleted = true)
        val others = item(memberId = OTHER_MEMBER)

        val items = savedItemRepository.findMineByIds(MEMBER, listOf(pending, classified, deleted, others, 999_999L))

        assertEquals(setOf(pending, classified), items.ids().toSet())
    }

    @Test
    fun `ID 를 하나도 주지 않으면 빈 목록이다`() {
        item()

        assertEquals(emptyList(), savedItemRepository.findMineByIds(MEMBER, emptyList()))
    }

    @Test
    fun `정리 전 저장물 ID 는 지우지 않은 내 정리 전 저장물만 준다`() {
        val pending = item(status = ProcessStatus.PENDING)
        val pendingOld = item(savedAt = NOW.minusSeconds(60), status = ProcessStatus.PENDING)
        item(status = ProcessStatus.PROCESSING)
        item(status = ProcessStatus.DONE)
        item(status = ProcessStatus.FAILED)
        item(status = ProcessStatus.PENDING, deleted = true)
        item(status = ProcessStatus.PENDING, memberId = OTHER_MEMBER)

        val ids = savedItemRepository.findPendingIds(MEMBER)

        assertEquals(setOf(pending, pendingOld), ids.toSet())
    }

    @Test
    fun `첫 페이지와 이어 받기와 개수는 필터마다 SavedItem 의 가져오기 목록 기준과 같은 저장물을 본다`() {
        for (status in ProcessStatus.entries) {
            for (category in listOf(null, Category.PLACE)) {
                item(status = status, category = category)
                item(status = status, category = category, deleted = true)
                item(status = status, category = category, memberId = OTHER_MEMBER)
            }
        }
        val beforeAll = ItemCursor(NOW.plusSeconds(1), 1)

        val expected = ImportFilter.entries.associateWith { listedIds(it) }

        for ((filter, ids) in expected) {
            assertEquals(ids, savedItemRepository.findImportItems(MEMBER, filter, after = null, limit = 50).ids())
            assertEquals(ids, savedItemRepository.findImportItems(MEMBER, filter, beforeAll, limit = 50).ids())
        }
        assertEquals(
            ImportCounts(
                all = expected.getValue(ImportFilter.ALL).size.toLong(),
                unclassified = expected.getValue(ImportFilter.UNCLASSIFIED).size.toLong(),
            ),
            savedItemRepository.countImportItems(MEMBER),
        )
    }

    /** 지우지 않은 내 저장물 중 도메인 판정([SavedItem.isInImportList])에 맞는 것. 저장한 시각이 모두 같아 ID 내림차순이다. */
    private fun listedIds(filter: ImportFilter): List<Long> =
        jdbcTemplate.queryForList("select id from saved_item order by id desc", Long::class.java)
            .mapNotNull { savedItemRepository.findById(it!!) }
            .filter { it.isOwnedBy(MEMBER) && it.isAlive() && it.isInImportList(filter) }
            .map { it.id!! }

    private fun item(
        memberId: Long = MEMBER,
        savedAt: Instant = NOW,
        status: ProcessStatus = ProcessStatus.PENDING,
        category: Category? = null,
        categorySource: CategorySource? = category?.let { CategorySource.AI },
        deleted: Boolean = false,
    ): Long {
        val number = ++sequence
        val id = savedItemRepository.insert(
            SavedItem.create(
                memberId = memberId,
                originalUrl = "https://blog.example.com/import/$number",
                normalizedUrl = "https://blog.example.com/import/$number",
                normalizedUrlHash = number.toString(16).padStart(64, '0'),
                platform = Platform.BLOG,
                collectLevel = CollectLevel.AUTO,
                memo = null,
                now = savedAt,
            ),
        ).id
        jdbcTemplate.update(
            "update saved_item set process_status = ?, category = ?, category_source = ?, deleted_at = ? where id = ?",
            status.name,
            category?.name,
            categorySource?.name,
            if (deleted) Timestamp.from(NOW) else null,
            id,
        )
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

    private fun classify(id: Long) {
        jdbcTemplate.update(
            "update saved_item set process_status = 'DONE', category = 'PLACE', category_source = 'AI' where id = ?",
            id,
        )
    }

    private fun List<SavedItem>.ids() = map { it.id!! }

    private fun SavedItem.cursor() = ItemCursor(createdAt, id!!)

    companion object {
        private const val MEMBER = 1L
        private const val OTHER_MEMBER = 2L

        /** ItemCursor.parse 가 받는 저장 시각의 양 끝. */
        private val MIN_CURSOR_AT = Instant.parse("1970-01-01T00:00:00Z")
        private val MAX_CURSOR_AT = Instant.parse("9999-12-31T23:59:59Z")
    }
}
