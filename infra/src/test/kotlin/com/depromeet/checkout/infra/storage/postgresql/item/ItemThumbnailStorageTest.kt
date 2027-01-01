package com.depromeet.checkout.infra.storage.postgresql.item

import com.depromeet.checkout.core.image.ImageFolder
import com.depromeet.checkout.core.image.ImageKey
import com.depromeet.checkout.core.item.AnalysisResult
import com.depromeet.checkout.core.item.Category
import com.depromeet.checkout.core.item.CategorySource
import com.depromeet.checkout.core.item.ItemFilter
import com.depromeet.checkout.core.item.ItemThumbnail
import com.depromeet.checkout.core.item.ProcessStatus
import com.depromeet.checkout.core.item.SavedItem
import com.depromeet.checkout.core.item.SavedItemInsertResult
import com.depromeet.checkout.core.item.SavedItemRepository
import com.depromeet.checkout.core.item.SavedLink
import com.depromeet.checkout.infra.storage.postgresql.StorageTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** 저장물에 적는 썸네일 파일 이름의 실제 DB 쿼리. */
class ItemThumbnailStorageTest : StorageTest() {
    @Autowired
    private lateinit var repository: SavedItemRepository

    @Test
    fun `파일 이름을 적고 이미 있으면 있던 이름을 돌려주며 version 과 수정 시각은 그대로다`() {
        val id = save("A")
        val before = repository.findById(id)!!
        val key = newKey()

        assertEquals(key, repository.assignThumbnailKey(id, key))
        assertEquals(key, repository.assignThumbnailKey(id, newKey()))

        assertEquals(before.copy(thumbnailKey = key), repository.findById(id))
        repository.clearThumbnailKey(id)
        assertEquals(before, repository.findById(id))
    }

    @Test
    fun `지웠거나 없는 저장물에는 적지 않고 지운 저장물의 이름은 비울 수 있다`() {
        val deleted = save("A")
        repository.delete(deleted, NOW)
        val hadThumbnail = save("B")
        repository.assignThumbnailKey(hadThumbnail, newKey())
        repository.delete(hadThumbnail, NOW)

        repository.clearThumbnailKey(hadThumbnail)

        assertNull(repository.assignThumbnailKey(deleted, newKey()))
        assertNull(repository.assignThumbnailKey(-1, newKey()))
        assertEquals(listOf(null, null), listOf(deleted, hadThumbnail).map { repository.findById(it)!!.thumbnailKey })
    }

    @Test
    fun `지우지 못한 파일 이름은 지운 저장물에만 다시 적고 지울 썸네일로 찾는다`() {
        val alive = save("A")
        val deleted = save("B")
        repository.delete(deleted, NOW)
        val before = repository.findById(deleted)!!
        val key = newKey()

        listOf(alive, deleted, -1).forEach { repository.restoreRemovableThumbnailKey(it, key) }

        assertNull(repository.findById(alive)!!.thumbnailKey)
        assertEquals(before.copy(thumbnailKey = key), repository.findById(deleted))
        assertEquals(listOf(ItemThumbnail(deleted, key)), repository.findRemovableThumbnails(limit = 10))
    }

    @Test
    fun `지울 썸네일은 지운 저장물의 것이고 회원의 썸네일은 지운 것까지 모두다`() {
        val alive = withThumbnail("A")
        val deleted = withThumbnail("B")
        val deletedLater = withThumbnail("C")
        val others = withThumbnail("A", memberId = OTHER)
        save("D")
        listOf(deleted, deletedLater, others).forEach { repository.delete(it.savedItemId, NOW) }

        assertEquals(listOf(deleted, deletedLater, others), repository.findRemovableThumbnails(limit = 10))
        assertEquals(listOf(deleted), repository.findRemovableThumbnails(limit = 1))
        assertEquals(setOf(alive, deleted, deletedLater), repository.findThumbnailsOf(MEMBER).toSet())
    }

    @Test
    fun `글로 정리한 저장물은 정리 실패여도 카드와 미확인 썸네일에 파일 이름이 나온다`() {
        val organized = withThumbnail("A")
        saveResult(organized.savedItemId)
        repository.updateProcessStatus(organized.savedItemId, ProcessStatus.FAILED, null, NOW)
        val withoutThumbnail = save("B")
        repository.updateProcessStatus(withoutThumbnail, ProcessStatus.DONE, null, NOW)

        val cards = repository.findCards(MEMBER, ItemFilter.ALL, after = null, limit = 10)
        val summary = repository.findCollectionSummary(MEMBER, recentLimit = 4)

        assertEquals(
            mapOf(organized.savedItemId to organized.key, withoutThumbnail to null),
            cards.associate { it.itemId to it.thumbnailKey },
        )
        assertEquals(null to organized.key, summary.unconfirmedThumbnailUrl to summary.unconfirmedThumbnailKey)
    }

    @Test
    fun `글 정리 결과가 없는 저장물의 썸네일은 미확인 썸네일로 고르지 않는다`() {
        val failed = withThumbnail("A")
        repository.updateProcessStatus(failed.savedItemId, ProcessStatus.FAILED, null, NOW)
        repository.changeCategory(failed.savedItemId, Category.PLACE, NOW)

        val summary = repository.findCollectionSummary(MEMBER, recentLimit = 4)

        assertEquals(1, summary.unconfirmedCount)
        assertNull(summary.unconfirmedThumbnailKey)
    }

    @Test
    fun `카테고리의 썸네일은 글로 정리한 저장물의 복사한 썸네일도 고르고 글 정리 결과가 없으면 고르지 않는다`() {
        val organized = withThumbnail("A")
        saveResult(organized.savedItemId)
        repository.updateProcessStatus(organized.savedItemId, ProcessStatus.DONE, null, NOW)
        val failed = withThumbnail("B")
        repository.updateProcessStatus(failed.savedItemId, ProcessStatus.FAILED, null, NOW)
        repository.changeCategory(failed.savedItemId, Category.PLACE, NOW)

        val found = repository.findCategoryCounts(MEMBER, except = emptySet()).single()

        assertEquals(Category.PLACE to 2L, found.category to found.count)
        assertEquals(organized.key, found.latestWithThumbnail?.shownThumbnailKey)
    }

    @Test
    fun `인사이트의 썸네일도 글로 정리한 저장물의 복사한 썸네일을 고르고 글 정리 결과가 없으면 고르지 않는다`() {
        val organized = withThumbnail("A")
        saveResult(organized.savedItemId)
        repository.updateProcessStatus(organized.savedItemId, ProcessStatus.DONE, null, NOW)
        val failed = withThumbnail("B")
        repository.updateProcessStatus(failed.savedItemId, ProcessStatus.FAILED, null, NOW)
        repository.changeCategory(failed.savedItemId, Category.PLACE, NOW)

        val found =
            repository.findRecentWithThumbnail(MEMBER, Category.PLACE, since = NOW, except = emptySet(), limit = 3)

        assertEquals(listOf(organized.key), found.map { it.shownThumbnailKey })
    }

    private fun saveResult(id: Long) {
        val item = repository.findById(id)!!
        val result = AnalysisResult(
            title = "홍길동의 성수동 카페 게시물",
            ogImageUrl = null,
            platform = item.platform,
            collectLevel = item.collectLevel,
            category = Category.PLACE,
            categorySource = CategorySource.AI,
            summary = "성수동 카페 소개",
            categoryData = null,
            promptVersion = "test",
        )
        assertEquals(1, repository.saveAnalysisResult(id, item.version, result, NOW))
    }

    private fun newKey() = ImageKey.create(ImageFolder.THUMBNAIL)

    private fun withThumbnail(code: String, memberId: Long = MEMBER): ItemThumbnail {
        val id = save(code, memberId)
        return ItemThumbnail(id, newKey().also { repository.assignThumbnailKey(id, it) })
    }

    private fun save(code: String, memberId: Long = MEMBER): Long {
        val link = SavedLink.of("https://www.instagram.com/p/$code/")
        val item = SavedItem.create(
            memberId = memberId,
            originalUrl = link.originalUrl,
            normalizedUrl = link.normalizedUrl,
            normalizedUrlHash = link.normalizedUrlHash,
            platform = link.platform,
            collectLevel = link.collectLevel,
            memo = null,
            now = NOW,
        )
        return (repository.insert(item) as SavedItemInsertResult.Inserted).id
    }

    private companion object {
        const val MEMBER = 1L
        const val OTHER = 2L
    }
}
