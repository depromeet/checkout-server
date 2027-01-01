package com.depromeet.checkout.infra.storage.postgresql.item

import com.depromeet.checkout.core.item.AnalysisResult
import com.depromeet.checkout.core.item.Category
import com.depromeet.checkout.core.item.CategorySource
import com.depromeet.checkout.core.item.ImportSource
import com.depromeet.checkout.core.item.ItemFailReason
import com.depromeet.checkout.core.item.ProcessStatus
import com.depromeet.checkout.core.item.SaveRoute
import com.depromeet.checkout.core.item.SavedItem
import com.depromeet.checkout.core.item.SavedItemEmbedding
import com.depromeet.checkout.core.item.SavedItemInsertResult
import com.depromeet.checkout.core.item.SavedItemRepository
import com.depromeet.checkout.core.link.CollectLevel
import com.depromeet.checkout.core.link.Platform
import com.depromeet.checkout.infra.storage.postgresql.StorageTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.sql.Timestamp
import java.time.Instant
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class JpaSavedItemRepositoryTest : StorageTest() {
    @Autowired
    private lateinit var savedItemRepository: SavedItemRepository

    @Test
    fun `새 링크를 삽입하면 새 ID 를 돌려준다`() {
        val result = savedItemRepository.insert(newItem())

        assertIs<SavedItemInsertResult.Inserted>(result)
        assertEquals(ProcessStatus.PENDING, savedItemRepository.findById(result.id)?.processStatus)
    }

    @Test
    fun `같은 회원이 같은 링크를 다시 삽입하면 기존 저장물을 돌려준다`() {
        val first = savedItemRepository.insert(newItem())

        val second = savedItemRepository.insert(newItem())

        assertEquals(SavedItemInsertResult.AlreadySaved(first.id), second)
    }

    @Test
    fun `다른 회원은 같은 링크를 따로 저장한다`() {
        val first = savedItemRepository.insert(newItem(memberId = 1))

        val second = savedItemRepository.insert(newItem(memberId = 2))

        assertIs<SavedItemInsertResult.Inserted>(second)
        assertNotEquals(first.id, second.id)
    }

    @Test
    fun `삭제한 링크를 다시 저장하면 새 행을 만든다`() {
        val first = savedItemRepository.insert(newItem())
        jdbcTemplate.update("update saved_item set deleted_at = now() where id = ?", first.id)

        val second = savedItemRepository.insert(newItem())

        assertIs<SavedItemInsertResult.Inserted>(second)
        assertNotEquals(first.id, second.id)
    }

    @Test
    fun `읽은 version 이 그대로면 분석 결과를 반영하고 version 을 올린다`() {
        val id = savedItemRepository.insert(newItem()).id
        val later = NOW.plusSeconds(60)

        val updated = savedItemRepository.saveAnalysisResult(id, 0, analysisResult(), later)

        assertEquals(1, updated)
        val item = assertNotNull(savedItemRepository.findById(id))
        assertEquals(1, item.version)
        assertEquals(Category.PLACE, item.category)
        assertEquals(mapOf("place_name" to "성수 카페"), item.categoryData)
        assertEquals(later, item.updatedAt)
    }

    @Test
    fun `version 이 어긋나면 분석 결과를 반영하지 않는다`() {
        val id = savedItemRepository.insert(newItem()).id
        savedItemRepository.saveAnalysisResult(id, 0, analysisResult(), NOW)

        val updated = savedItemRepository.saveAnalysisResult(id, 0, analysisResult(summary = "늦은 결과"), NOW)

        assertEquals(0, updated)
        assertEquals("요약", savedItemRepository.findById(id)?.summary)
    }

    @Test
    fun `삭제된 저장물에는 분석 결과를 반영하지 않는다`() {
        val id = savedItemRepository.insert(newItem()).id
        jdbcTemplate.update("update saved_item set deleted_at = now() where id = ?", id)

        val updated = savedItemRepository.saveAnalysisResult(id, 0, analysisResult(), NOW)

        assertEquals(0, updated)
    }

    @Test
    fun `카테고리를 고치면 출처는 USER 가 되고 상세 정보는 비고 version 이 오른다`() {
        val id = savedItemRepository.insert(newItem()).id
        savedItemRepository.saveAnalysisResult(id, 0, analysisResult(), NOW)
        savedItemRepository.updateProcessStatus(id, ProcessStatus.DONE, null, NOW)

        val updated = savedItemRepository.changeCategory(id, Category.SHOPPING, NOW)

        assertEquals(1, updated)
        val item = assertNotNull(savedItemRepository.findById(id))
        assertEquals(Category.SHOPPING, item.category)
        assertEquals(CategorySource.USER, item.categorySource)
        assertNull(item.categoryData)
        assertEquals(2, item.version)
    }

    @Test
    fun `AI 가 고른 것과 같은 카테고리를 고르면 출처만 USER 가 되고 상세 정보는 남는다`() {
        val id = savedItemRepository.insert(newItem()).id
        savedItemRepository.saveAnalysisResult(id, 0, analysisResult(), NOW)
        savedItemRepository.updateProcessStatus(id, ProcessStatus.DONE, null, NOW)
        val before = assertNotNull(savedItemRepository.findById(id))

        savedItemRepository.changeCategory(id, assertNotNull(before.category), NOW)

        val item = assertNotNull(savedItemRepository.findById(id))
        assertEquals(before.category to CategorySource.USER, item.category to item.categorySource)
        assertEquals(assertNotNull(before.categoryData), item.categoryData)
    }

    @Test
    fun `처리 중인 저장물은 카테고리를 고칠 수 없다`() {
        val id = savedItemRepository.insert(newItem()).id
        savedItemRepository.updateProcessStatus(id, ProcessStatus.PROCESSING, null, NOW)

        val updated = savedItemRepository.changeCategory(id, Category.SHOPPING, NOW)

        assertEquals(0, updated)
    }

    @Test
    fun `정리 전 저장물은 카테고리를 고칠 수 없다`() {
        val id = savedItemRepository.insert(newItem()).id

        val updated = savedItemRepository.changeCategory(id, Category.SHOPPING, NOW)

        assertEquals(0, updated)
        assertNull(savedItemRepository.findById(id)?.category)
    }

    @Test
    fun `정리 실패 저장물은 카테고리를 고칠 수 있다`() {
        val id = savedItemRepository.insert(newItem()).id
        savedItemRepository.updateProcessStatus(id, ProcessStatus.FAILED, ItemFailReason.TEMPORARY, NOW)

        val updated = savedItemRepository.changeCategory(id, Category.SHOPPING, NOW)

        assertEquals(1, updated)
        assertEquals(Category.SHOPPING, savedItemRepository.findById(id)?.category)
    }

    @Test
    fun `삭제된 저장물은 카테고리를 고칠 수 없다`() {
        val id = savedItemRepository.insert(newItem()).id
        savedItemRepository.updateProcessStatus(id, ProcessStatus.DONE, null, NOW)
        jdbcTemplate.update("update saved_item set deleted_at = now() where id = ?", id)

        val updated = savedItemRepository.changeCategory(id, Category.SHOPPING, NOW)

        assertEquals(0, updated)
    }

    @Test
    fun `화면 처리 상태를 바꿔도 version 은 그대로다`() {
        val id = savedItemRepository.insert(newItem()).id

        savedItemRepository.updateProcessStatus(id, ProcessStatus.FAILED, ItemFailReason.DAILY_LIMIT, NOW)

        val item = assertNotNull(savedItemRepository.findById(id))
        assertEquals(ProcessStatus.FAILED, item.processStatus)
        assertEquals(ItemFailReason.DAILY_LIMIT, item.failCode)
        assertEquals(0, item.version)
    }

    @Test
    fun `주제어를 교체하면 겹치는 주제어가 있어도 새 목록 순서로 바뀐다`() {
        val id = savedItemRepository.insert(newItem()).id
        savedItemRepository.replaceKeywords(id, listOf("카페", "성수"), NOW)

        savedItemRepository.replaceKeywords(id, listOf("성수", "디저트", "성수"), NOW)

        val keywords = savedItemRepository.findKeywords(id)
        assertEquals(listOf("성수", "디저트"), keywords.map { it.keyword })
        assertEquals(listOf(0, 1), keywords.map { it.sortOrder })
    }

    @Test
    fun `임베딩을 저장하고 같은 벡터로 읽는다`() {
        val id = savedItemRepository.insert(newItem()).id
        val vector = floatArrayOf(0.1f, -2.5f, 3.0f)

        val saved = savedItemRepository.saveEmbedding(SavedItemEmbedding(id, 1, vector, "embed-model", 2, NOW))

        assertTrue(saved)
        val found = assertNotNull(savedItemRepository.findEmbedding(id))
        assertContentEquals(vector, found.vector)
        assertEquals(3, found.dimension)
        assertEquals(2, found.savedItemVersion)
    }

    @Test
    fun `더 높은 저장물 버전으로 임베딩을 다시 만들면 덮어쓴다`() {
        val id = savedItemRepository.insert(newItem()).id
        savedItemRepository.saveEmbedding(SavedItemEmbedding(id, 1, floatArrayOf(1f), "old", 1, NOW))

        val saved = savedItemRepository.saveEmbedding(SavedItemEmbedding(id, 1, floatArrayOf(2f, 3f), "new", 2, NOW))

        assertTrue(saved)
        val found = assertNotNull(savedItemRepository.findEmbedding(id))
        assertContentEquals(floatArrayOf(2f, 3f), found.vector)
        assertEquals("new", found.embeddingModel)
        assertEquals(2, found.savedItemVersion)
    }

    @Test
    fun `더 낮거나 같은 저장물 버전의 임베딩은 기존 행을 덮지 않는다`() {
        val id = savedItemRepository.insert(newItem()).id
        savedItemRepository.saveEmbedding(SavedItemEmbedding(id, 1, floatArrayOf(1f), "current", 2, NOW))

        val older = savedItemRepository.saveEmbedding(SavedItemEmbedding(id, 1, floatArrayOf(9f), "older", 1, NOW))
        val same = savedItemRepository.saveEmbedding(SavedItemEmbedding(id, 1, floatArrayOf(8f), "same", 2, NOW))

        assertFalse(older)
        assertFalse(same)
        val found = assertNotNull(savedItemRepository.findEmbedding(id))
        assertContentEquals(floatArrayOf(1f), found.vector)
        assertEquals("current", found.embeddingModel)
        assertEquals(2, found.savedItemVersion)
    }

    @Test
    fun `임베딩을 만든 저장물 버전이 기준 버전 이하이면 지운다`() {
        val older = savedItemRepository.insert(newItem()).id
        val same = savedItemRepository.insert(newItem(hash = "b".repeat(64))).id
        savedItemRepository.saveEmbedding(SavedItemEmbedding(older, 1, floatArrayOf(1f), "embed-model", 1, NOW))
        savedItemRepository.saveEmbedding(SavedItemEmbedding(same, 1, floatArrayOf(1f), "embed-model", 2, NOW))

        val olderDeleted = savedItemRepository.deleteEmbeddingUpTo(older, 2)
        val sameDeleted = savedItemRepository.deleteEmbeddingUpTo(same, 2)

        assertTrue(olderDeleted)
        assertTrue(sameDeleted)
        assertNull(savedItemRepository.findEmbedding(older))
        assertNull(savedItemRepository.findEmbedding(same))
    }

    @Test
    fun `기준 버전보다 새 저장물 버전으로 만든 임베딩은 지우지 않는다`() {
        val id = savedItemRepository.insert(newItem()).id
        savedItemRepository.saveEmbedding(SavedItemEmbedding(id, 1, floatArrayOf(1f), "embed-model", 3, NOW))

        val deleted = savedItemRepository.deleteEmbeddingUpTo(id, 2)

        assertFalse(deleted)
        assertEquals(3, assertNotNull(savedItemRepository.findEmbedding(id)).savedItemVersion)
    }

    @Test
    fun `임베딩이 없는 저장물은 지울 것이 없다`() {
        val id = savedItemRepository.insert(newItem()).id

        val deleted = savedItemRepository.deleteEmbeddingUpTo(id, 5)

        assertFalse(deleted)
    }

    @Test
    fun `확인 북마크 시작 시점 컬럼은 새 저장물에서 비어 있게 읽힌다`() {
        val id = savedItemRepository.insert(newItem()).id

        val found = assertNotNull(savedItemRepository.findById(id))

        assertNull(found.confirmedAt)
        assertNull(found.bookmarkedAt)
        assertNull(found.videoStartSeconds)
    }

    @Test
    fun `확인 북마크 시작 시점 컬럼을 읽는다`() {
        val id = savedItemRepository.insert(newItem()).id
        jdbcTemplate.update(
            "update saved_item set confirmed_at = ?, bookmarked_at = ?, video_start_seconds = 75 where id = ?",
            Timestamp.from(NOW),
            Timestamp.from(NOW.plusSeconds(1)),
            id,
        )

        val found = assertNotNull(savedItemRepository.findById(id))

        assertEquals(NOW, found.confirmedAt)
        assertEquals(NOW.plusSeconds(1), found.bookmarkedAt)
        assertEquals(75, found.videoStartSeconds)
    }

    @Test
    fun `확인하면 확인 시각만 채우고 version 과 수정 시각은 그대로다`() {
        val id = savedItemRepository.insert(newItem()).id

        val updated = savedItemRepository.confirm(id, NOW.plusSeconds(10))

        val found = assertNotNull(savedItemRepository.findById(id))
        assertEquals(1, updated)
        assertEquals(NOW.plusSeconds(10), found.confirmedAt)
        assertEquals(0, found.version)
        assertEquals(NOW, found.updatedAt)
    }

    @Test
    fun `이미 확인한 저장물은 처음 확인 시각을 그대로 둔다`() {
        val id = savedItemRepository.insert(newItem()).id
        savedItemRepository.confirm(id, NOW.plusSeconds(10))

        val updated = savedItemRepository.confirm(id, NOW.plusSeconds(20))

        assertEquals(0, updated)
        assertEquals(NOW.plusSeconds(10), savedItemRepository.findById(id)?.confirmedAt)
    }

    @Test
    fun `북마크를 켜면 북마크 시각만 채우고 version 과 수정 시각은 그대로다`() {
        val id = savedItemRepository.insert(newItem()).id

        val updated = savedItemRepository.bookmark(id, NOW.plusSeconds(10))

        val found = assertNotNull(savedItemRepository.findById(id))
        assertEquals(1, updated)
        assertEquals(NOW.plusSeconds(10), found.bookmarkedAt)
        assertEquals(0, found.version)
        assertEquals(NOW, found.updatedAt)
    }

    @Test
    fun `이미 켠 북마크를 다시 켜면 처음 북마크 시각을 그대로 둔다`() {
        val id = savedItemRepository.insert(newItem()).id
        savedItemRepository.bookmark(id, NOW.plusSeconds(10))

        val updated = savedItemRepository.bookmark(id, NOW.plusSeconds(20))

        assertEquals(0, updated)
        assertEquals(NOW.plusSeconds(10), savedItemRepository.findById(id)?.bookmarkedAt)
    }

    @Test
    fun `북마크를 끄면 북마크 시각만 비우고 version 과 수정 시각은 그대로다`() {
        val id = savedItemRepository.insert(newItem()).id
        savedItemRepository.bookmark(id, NOW.plusSeconds(10))

        val updated = savedItemRepository.unbookmark(id)

        val found = assertNotNull(savedItemRepository.findById(id))
        assertEquals(1, updated)
        assertNull(found.bookmarkedAt)
        assertEquals(0, found.version)
        assertEquals(NOW, found.updatedAt)
    }

    @Test
    fun `꺼진 북마크를 다시 끄면 바꾸지 않는다`() {
        val id = savedItemRepository.insert(newItem()).id

        val updated = savedItemRepository.unbookmark(id)

        assertEquals(0, updated)
        assertNull(savedItemRepository.findById(id)?.bookmarkedAt)
    }

    @Test
    fun `본 횟수를 세면 1 오르고 version 과 수정 시각은 그대로다`() {
        val id = savedItemRepository.insert(newItem()).id
        val before = assertNotNull(savedItemRepository.findById(id))

        val updated = savedItemRepository.addView(id, NOW.plusSeconds(10))

        assertEquals(1, updated)
        assertEquals(0 to null, before.viewCount to before.lastViewedAt)
        assertEquals(
            before.copy(viewCount = 1, lastViewedAt = NOW.plusSeconds(10)),
            savedItemRepository.findById(id),
        )
    }

    @Test
    fun `마지막으로 센 지 3초가 지나야 본 횟수를 다시 센다`() {
        val id = savedItemRepository.insert(newItem()).id
        savedItemRepository.addView(id, NOW)

        val within = savedItemRepository.addView(id, NOW.plusSeconds(3))
        val after = savedItemRepository.addView(id, NOW.plusMillis(3001))

        val found = assertNotNull(savedItemRepository.findById(id))
        assertEquals(0 to 1, within to after)
        assertEquals(2 to NOW.plusMillis(3001), found.viewCount to found.lastViewedAt)
    }

    @Test
    fun `동시에 여러 번 열어도 본 횟수는 한 번만 오른다`() {
        val id = savedItemRepository.insert(newItem()).id

        val executor = Executors.newFixedThreadPool(8)
        val updated = try {
            executor.invokeAll(List(8) { Callable { savedItemRepository.addView(id, NOW) } }).map { it.get() }
        } finally {
            executor.shutdownNow()
        }

        assertEquals(1, updated.sum())
        assertEquals(1, savedItemRepository.findById(id)?.viewCount)
    }

    @Test
    fun `지운 저장물은 본 횟수를 세지 않는다`() {
        val id = savedItemRepository.insert(newItem()).id
        jdbcTemplate.update("update saved_item set deleted_at = ? where id = ?", Timestamp.from(NOW), id)

        val updated = savedItemRepository.addView(id, NOW.plusSeconds(10))

        assertEquals(0 to 0, updated to savedItemRepository.findById(id)?.viewCount)
    }

    @Test
    fun `지운 저장물은 확인하거나 북마크를 바꾸지 않는다`() {
        val id = savedItemRepository.insert(newItem()).id
        jdbcTemplate.update("update saved_item set deleted_at = ? where id = ?", Timestamp.from(NOW), id)

        val confirmed = savedItemRepository.confirm(id, NOW.plusSeconds(10))
        val bookmarked = savedItemRepository.bookmark(id, NOW.plusSeconds(10))

        val found = assertNotNull(savedItemRepository.findById(id))
        assertEquals(0, confirmed)
        assertEquals(0, bookmarked)
        assertNull(found.confirmedAt)
        assertNull(found.bookmarkedAt)
    }

    @Test
    fun `같은 링크를 찾을 때 지운 저장물과 다른 회원의 저장물은 보지 않는다`() {
        val deleted = savedItemRepository.insert(newItem()).id
        jdbcTemplate.update("update saved_item set deleted_at = now() where id = ?", deleted)
        savedItemRepository.insert(newItem(memberId = 2))
        val active = savedItemRepository.insert(newItem()).id

        val found = savedItemRepository.findActiveByUrlHash(1, "a".repeat(64))

        assertEquals(active, found?.id)
        assertNull(savedItemRepository.findActiveByUrlHash(1, "b".repeat(64)))
    }

    @Test
    fun `링크 1,000개 중 내가 저장했고 지우지 않은 것의 해시만 준다`() {
        val hashes = (1..1_000).map { it.toString(16).padStart(64, '0') }
        val deleted = savedItemRepository.insert(newItem(hash = hashes[0])).id
        savedItemRepository.delete(deleted, NOW)
        savedItemRepository.insert(newItem(memberId = 2, hash = hashes[1]))
        savedItemRepository.insert(newItem(hash = hashes[2]))
        savedItemRepository.insert(newItem(hash = hashes[999]))
        savedItemRepository.insert(newItem(hash = "a".repeat(64)))

        val found = savedItemRepository.findActiveUrlHashes(1, hashes.toSet())

        assertEquals(setOf(hashes[2], hashes[999]), found)
    }

    @Test
    fun `찾을 해시가 없으면 빈 결과다`() {
        savedItemRepository.insert(newItem())

        assertEquals(emptySet(), savedItemRepository.findActiveUrlHashes(1, emptySet()))
    }

    @Test
    fun `그 시각 이후 만든 저장물 수는 지운 저장물도 센다`() {
        val deleted = savedItemRepository.insert(newItem(hash = "b".repeat(64))).id
        jdbcTemplate.update("update saved_item set deleted_at = now() where id = ?", deleted)
        savedItemRepository.insert(newItem())

        assertEquals(2, savedItemRepository.countCreatedSince(setOf(1), NOW))
    }

    @Test
    fun `그 시각 이후 만든 저장물 수는 그 전에 만든 것과 다른 회원의 것을 세지 않는다`() {
        savedItemRepository.insert(newItem(createdAt = NOW.minusMillis(1)))
        savedItemRepository.insert(newItem(memberId = 2))

        assertEquals(0, savedItemRepository.countCreatedSince(setOf(1), NOW))
    }

    @Test
    fun `그 시각 이후 만든 저장물 수는 여러 회원의 것을 함께 센다`() {
        savedItemRepository.insert(newItem(memberId = 1))
        savedItemRepository.insert(newItem(memberId = 3))
        savedItemRepository.insert(newItem(memberId = 2))

        assertEquals(2, savedItemRepository.countCreatedSince(setOf(1, 3), NOW))
    }

    @Test
    fun `저장물을 지우면 삭제 시각만 채우고 version 과 수정 시각은 그대로다`() {
        val id = savedItemRepository.insert(newItem()).id
        val deletedAt = NOW.plusSeconds(60)

        val deleted = savedItemRepository.delete(id, deletedAt)

        assertEquals(1, deleted)
        val item = assertNotNull(savedItemRepository.findById(id))
        assertEquals(deletedAt, item.deletedAt)
        assertEquals(0, item.version)
        assertEquals(NOW, item.updatedAt)
    }

    @Test
    fun `저장물을 지우면 임베딩 행도 지운다`() {
        val id = savedItemRepository.insert(newItem()).id
        savedItemRepository.saveEmbedding(SavedItemEmbedding(id, 1, floatArrayOf(1f), "embed-model", 0, NOW))

        savedItemRepository.delete(id, NOW)

        assertNull(savedItemRepository.findEmbedding(id))
    }

    @Test
    fun `검색 대상 임베딩은 그 회원의 지우지 않은 저장물만이다`() {
        val mine = savedItemRepository.insert(newItem(memberId = 1)).id
        val others = savedItemRepository.insert(newItem(memberId = 2)).id
        val deleted = savedItemRepository.insert(newItem(memberId = 1, hash = "d".repeat(64))).id
        savedItemRepository.saveEmbedding(SavedItemEmbedding(mine, 1, floatArrayOf(1f), "embed-model", 0, NOW))
        savedItemRepository.saveEmbedding(SavedItemEmbedding(others, 2, floatArrayOf(1f), "embed-model", 0, NOW))
        savedItemRepository.delete(deleted, NOW)
        // 지운 뒤 늦게 끝난 임베딩 작업이 행을 남긴 경우다.
        savedItemRepository.saveEmbedding(SavedItemEmbedding(deleted, 1, floatArrayOf(1f), "embed-model", 0, NOW))

        val found = savedItemRepository.findEmbeddings(1)

        assertEquals(listOf(mine), found.map { it.savedItemId })
    }

    @Test
    fun `임베딩 행의 회원이 저장물의 회원과 다르면 검색 대상이 아니다`() {
        val othersItem = savedItemRepository.insert(newItem(memberId = 2)).id
        savedItemRepository.saveEmbedding(SavedItemEmbedding(othersItem, 1, floatArrayOf(1f), "embed-model", 0, NOW))

        val found = savedItemRepository.findEmbeddings(1)

        assertTrue(found.none { it.savedItemId == othersItem })
    }

    @Test
    fun `이미 지운 저장물은 다시 지우지 않는다`() {
        val id = savedItemRepository.insert(newItem()).id
        savedItemRepository.delete(id, NOW)

        val deleted = savedItemRepository.delete(id, NOW.plusSeconds(60))

        assertEquals(0, deleted)
        assertEquals(NOW, savedItemRepository.findById(id)?.deletedAt)
    }

    @Test
    fun `메모를 바꾸면 메모와 수정 시각을 바꾸고 version 을 올린다`() {
        val id = savedItemRepository.insert(newItem()).id
        savedItemRepository.updateProcessStatus(id, ProcessStatus.DONE, null, NOW)
        val changedAt = NOW.plusSeconds(60)

        val updated = savedItemRepository.updateMemo(id, "주말에 갈 곳", changedAt)

        assertEquals(1, updated)
        val item = assertNotNull(savedItemRepository.findById(id))
        assertEquals("주말에 갈 곳", item.memo)
        assertEquals(1, item.version)
        assertEquals(changedAt, item.updatedAt)
    }

    @Test
    fun `메모를 null 로 바꾸면 지운다`() {
        val id = savedItemRepository.insert(newItem(memo = "지울 메모")).id
        savedItemRepository.updateProcessStatus(id, ProcessStatus.DONE, null, NOW)

        savedItemRepository.updateMemo(id, null, NOW)

        assertNull(savedItemRepository.findById(id)?.memo)
    }

    @Test
    fun `메모를 바꿔도 직접 고른 카테고리는 그대로다`() {
        val id = savedItemRepository.insert(newItem()).id
        savedItemRepository.updateProcessStatus(id, ProcessStatus.DONE, null, NOW)
        savedItemRepository.changeCategory(id, Category.SHOPPING, NOW)

        savedItemRepository.updateMemo(id, "메모", NOW)

        val item = assertNotNull(savedItemRepository.findById(id))
        assertEquals(Category.SHOPPING, item.category)
        assertEquals(CategorySource.USER, item.categorySource)
        assertEquals(2, item.version)
    }

    @Test
    fun `메모를 넣어 저장하면 저장한 시각이 메모 시각이다`() {
        val id = savedItemRepository.insert(newItem(memo = "메모")).id

        assertEquals(NOW, savedItemRepository.findById(id)?.memoWrittenAt)
    }

    @Test
    fun `메모를 쓰거나 고치면 메모 시각을 채우고 지우면 그대로 둔다`() {
        val id = savedItemRepository.insert(newItem()).id
        savedItemRepository.updateProcessStatus(id, ProcessStatus.DONE, null, NOW)

        savedItemRepository.updateMemo(id, "메모", NOW.plusSeconds(1))
        val written = savedItemRepository.findById(id)?.memoWrittenAt
        savedItemRepository.updateMemo(id, "고친 메모", NOW.plusSeconds(2))
        val changed = savedItemRepository.findById(id)?.memoWrittenAt
        savedItemRepository.updateMemo(id, null, NOW.plusSeconds(3))
        val cleared = savedItemRepository.findById(id)?.memoWrittenAt

        assertEquals(NOW.plusSeconds(1), written)
        assertEquals(NOW.plusSeconds(2), changed)
        assertEquals(NOW.plusSeconds(2), cleared)
    }

    @Test
    fun `정리 실패로 끝내면 카테고리가 없는 저장물을 AI 가 고른 기타로 두고 version 을 올린다`() {
        val id = savedItemRepository.insert(newItem(memo = "메모")).id

        val updated = savedItemRepository.failProcessing(id, ItemFailReason.DAILY_LIMIT, NOW.plusSeconds(1))

        assertEquals(1, updated)
        val item = assertNotNull(savedItemRepository.findById(id))
        assertEquals(ProcessStatus.FAILED to ItemFailReason.DAILY_LIMIT, item.processStatus to item.failCode)
        assertEquals(Category.ETC to CategorySource.AI, item.category to item.categorySource)
        assertEquals("메모", item.memo)
        assertEquals(1, item.version)
        assertEquals(NOW.plusSeconds(1), item.updatedAt)
    }

    @Test
    fun `정리 실패로 끝내도 이미 있는 카테고리와 version 은 그대로다`() {
        val found = savedItemRepository.insert(newItem(hash = "1".repeat(64))).id
        savedItemRepository.saveAnalysisResult(found, 0, analysisResult(), NOW)
        val chosen = savedItemRepository.insert(newItem(hash = "2".repeat(64))).id
        savedItemRepository.updateProcessStatus(chosen, ProcessStatus.FAILED, ItemFailReason.TEMPORARY, NOW)
        savedItemRepository.changeCategory(chosen, Category.SHOPPING, NOW)

        listOf(found, chosen).forEach { savedItemRepository.failProcessing(it, ItemFailReason.DAILY_LIMIT, NOW) }

        val items = listOf(found, chosen).map { savedItemRepository.findById(it)!! }
        assertEquals(
            List(2) { ProcessStatus.FAILED to ItemFailReason.DAILY_LIMIT },
            items.map {
                it.processStatus to
                    it.failCode
            },
        )
        assertEquals(
            listOf(Category.PLACE to CategorySource.AI, Category.SHOPPING to CategorySource.USER),
            items.map { it.category to it.categorySource },
        )
        assertEquals(mapOf("place_name" to "성수 카페"), items.first().categoryData)
        assertEquals(listOf(1L, 1L), items.map { it.version })
    }

    @Test
    fun `지운 저장물은 정리 실패로 끝내지 않는다`() {
        val id = savedItemRepository.insert(newItem()).id
        savedItemRepository.delete(id, NOW)

        assertEquals(0, savedItemRepository.failProcessing(id, ItemFailReason.TEMPORARY, NOW))
        assertNull(savedItemRepository.findById(id)?.category)
    }

    @Test
    fun `자동 분류 오류면 미분류 저장물을 AI 가 고른 기타로 두고 version 을 올린다`() {
        val id = savedItemRepository.insert(newItem()).id
        savedItemRepository.updateProcessStatus(id, ProcessStatus.FAILED, ItemFailReason.ACCESS_DENIED, NOW)

        val updated = savedItemRepository.fallBackToEtc(id, NOW.plusSeconds(1))

        assertEquals(1, updated)
        val item = assertNotNull(savedItemRepository.findById(id))
        assertEquals(Category.ETC, item.category)
        assertEquals(CategorySource.AI, item.categorySource)
        assertEquals(ProcessStatus.FAILED, item.processStatus)
        assertEquals(1, item.version)
    }

    @Test
    fun `자동 분류 오류면 AI 가 고른 카테고리가 있는 정리 실패 저장물도 기타로 둔다`() {
        val id = savedItemRepository.insert(newItem()).id
        savedItemRepository.updateProcessStatus(id, ProcessStatus.FAILED, ItemFailReason.ACCESS_DENIED, NOW)
        savedItemRepository.saveAnalysisResult(id, 0, analysisResult().copy(category = Category.PLACE), NOW)

        val updated = savedItemRepository.fallBackToEtc(id, NOW.plusSeconds(1))

        assertEquals(1, updated)
        assertEquals(Category.ETC, savedItemRepository.findById(id)?.category)
    }

    @Test
    fun `자동 분류 오류여도 직접 고른 카테고리와 정리 중 저장물은 바꾸지 않는다`() {
        val chosen = savedItemRepository.insert(newItem(hash = "1".repeat(64))).id
        savedItemRepository.updateProcessStatus(chosen, ProcessStatus.DONE, null, NOW)
        savedItemRepository.changeCategory(chosen, Category.PLACE, NOW)
        val processing = savedItemRepository.insert(newItem(hash = "2".repeat(64))).id
        savedItemRepository.updateProcessStatus(processing, ProcessStatus.PROCESSING, null, NOW)

        val updated = listOf(chosen, processing).sumOf { savedItemRepository.fallBackToEtc(it, NOW) }

        assertEquals(0, updated)
        assertEquals(Category.PLACE, savedItemRepository.findById(chosen)?.category)
        assertNull(savedItemRepository.findById(processing)?.category)
    }

    @Test
    fun `자동 분류 오류면 카테고리 없이 정리가 끝난 저장물을 AI 가 고른 기타로 두고 version 을 올린다`() {
        val id = savedItemRepository.insert(newItem()).id
        savedItemRepository.updateProcessStatus(id, ProcessStatus.DONE, null, NOW)
        val before = assertNotNull(savedItemRepository.findById(id)).version

        val updated = savedItemRepository.fallBackToEtc(id, NOW.plusSeconds(1))

        assertEquals(1, updated)
        val item = assertNotNull(savedItemRepository.findById(id))
        assertEquals(Category.ETC, item.category)
        assertEquals(CategorySource.AI, item.categorySource)
        assertEquals(ProcessStatus.DONE, item.processStatus)
        assertEquals(before + 1, item.version)
    }

    @Test
    fun `자동 분류 오류면 AI 가 기타로 고르고 정리가 끝난 저장물도 다시 기타로 두고 카테고리 상세를 지운다`() {
        val id = savedItemRepository.insert(newItem()).id
        savedItemRepository.saveAnalysisResult(id, 0, analysisResult().copy(category = Category.ETC), NOW)
        savedItemRepository.updateProcessStatus(id, ProcessStatus.DONE, null, NOW)
        val before = assertNotNull(savedItemRepository.findById(id)).version

        val updated = savedItemRepository.fallBackToEtc(id, NOW.plusSeconds(1))

        assertEquals(1, updated)
        val item = assertNotNull(savedItemRepository.findById(id))
        assertEquals(Category.ETC, item.category)
        assertEquals(CategorySource.AI, item.categorySource)
        assertNull(item.categoryData)
        assertEquals(before + 1, item.version)
    }

    @Test
    fun `자동 분류 오류여도 AI 가 기타가 아닌 카테고리를 고르고 정리가 끝난 저장물은 바꾸지 않는다`() {
        val id = savedItemRepository.insert(newItem()).id
        savedItemRepository.saveAnalysisResult(id, 0, analysisResult(), NOW)
        savedItemRepository.updateProcessStatus(id, ProcessStatus.DONE, null, NOW)
        val before = assertNotNull(savedItemRepository.findById(id)).version

        val updated = savedItemRepository.fallBackToEtc(id, NOW.plusSeconds(1))

        assertEquals(0, updated)
        val item = assertNotNull(savedItemRepository.findById(id))
        assertEquals(Category.PLACE, item.category)
        assertEquals(CategorySource.AI, item.categorySource)
        assertEquals(before, item.version)
    }

    @Test
    fun `자동 분류 오류여도 직접 기타를 고르고 정리가 끝난 저장물은 바꾸지 않는다`() {
        val id = savedItemRepository.insert(newItem()).id
        savedItemRepository.updateProcessStatus(id, ProcessStatus.DONE, null, NOW)
        savedItemRepository.changeCategory(id, Category.ETC, NOW)
        val before = assertNotNull(savedItemRepository.findById(id)).version

        val updated = savedItemRepository.fallBackToEtc(id, NOW.plusSeconds(1))

        assertEquals(0, updated)
        val item = assertNotNull(savedItemRepository.findById(id))
        assertEquals(CategorySource.USER, item.categorySource)
        assertEquals(before, item.version)
    }

    @Test
    fun `자동 분류 오류여도 지운 저장물은 바꾸지 않는다`() {
        val id = savedItemRepository.insert(newItem()).id
        savedItemRepository.updateProcessStatus(id, ProcessStatus.DONE, null, NOW)
        savedItemRepository.delete(id, NOW)

        val updated = savedItemRepository.fallBackToEtc(id, NOW.plusSeconds(1))

        assertEquals(0, updated)
        assertNull(jdbcTemplate.queryForObject("select category from saved_item where id = ?", String::class.java, id))
    }

    @Test
    fun `정리 실패 저장물은 메모를 바꿀 수 있다`() {
        val id = savedItemRepository.insert(newItem()).id
        savedItemRepository.updateProcessStatus(id, ProcessStatus.FAILED, ItemFailReason.TEMPORARY, NOW)

        val updated = savedItemRepository.updateMemo(id, "메모", NOW)

        assertEquals(1, updated)
        assertEquals("메모", savedItemRepository.findById(id)?.memo)
    }

    @Test
    fun `정리 전 · 정리 중 저장물은 메모를 바꾸지 않는다`() {
        listOf(ProcessStatus.PENDING, ProcessStatus.PROCESSING).forEachIndexed { index, status ->
            val id = savedItemRepository.insert(newItem(hash = index.toString().repeat(64))).id
            savedItemRepository.updateProcessStatus(id, status, null, NOW)

            val updated = savedItemRepository.updateMemo(id, "메모", NOW)

            assertEquals(0, updated)
            assertNull(savedItemRepository.findById(id)?.memo)
        }
    }

    @Test
    fun `정리 실패 저장물은 메모를 지울 수 있다`() {
        val id = savedItemRepository.insert(newItem(memo = "지울 메모")).id
        savedItemRepository.updateProcessStatus(id, ProcessStatus.FAILED, ItemFailReason.TEMPORARY, NOW)

        val updated = savedItemRepository.updateMemo(id, null, NOW)

        assertEquals(1, updated)
        assertNull(savedItemRepository.findById(id)?.memo)
    }

    @Test
    fun `정리 전 · 정리 중 저장물은 메모를 지우지 않는다`() {
        listOf(ProcessStatus.PENDING, ProcessStatus.PROCESSING).forEachIndexed { index, status ->
            val id = savedItemRepository.insert(newItem(hash = index.toString().repeat(64), memo = "메모")).id
            savedItemRepository.updateProcessStatus(id, status, null, NOW)

            val updated = savedItemRepository.updateMemo(id, null, NOW)

            assertEquals(0, updated)
            assertEquals("메모", savedItemRepository.findById(id)?.memo)
        }
    }

    @Test
    fun `지금 메모와 같은 값이면 바꾸지 않고 version 도 그대로다`() {
        val id = savedItemRepository.insert(newItem(memo = "같은 메모")).id
        savedItemRepository.updateProcessStatus(id, ProcessStatus.DONE, null, NOW)

        val updated = savedItemRepository.updateMemo(id, "같은 메모", NOW.plusSeconds(60))

        assertEquals(0, updated)
        val item = assertNotNull(savedItemRepository.findById(id))
        assertEquals(0, item.version)
        assertEquals(NOW, item.updatedAt)
    }

    @Test
    fun `메모가 없는 저장물을 지우면 바꾸지 않고 version 도 그대로다`() {
        val id = savedItemRepository.insert(newItem()).id
        savedItemRepository.updateProcessStatus(id, ProcessStatus.DONE, null, NOW)

        val updated = savedItemRepository.updateMemo(id, null, NOW.plusSeconds(60))

        assertEquals(0, updated)
        assertEquals(0, savedItemRepository.findById(id)?.version)
    }

    @Test
    fun `지운 저장물은 메모를 바꾸지 않는다`() {
        val id = savedItemRepository.insert(newItem()).id
        savedItemRepository.updateProcessStatus(id, ProcessStatus.DONE, null, NOW)
        savedItemRepository.delete(id, NOW)

        val updated = savedItemRepository.updateMemo(id, "메모", NOW)

        assertEquals(0, updated)
        assertNull(savedItemRepository.findById(id)?.memo)
    }

    @Test
    fun `다시 정리하면 정리 실패 저장물을 정리 전으로 되돌리고 실패 원인을 비운다`() {
        val id = savedItemRepository.insert(newItem(memo = "메모")).id
        savedItemRepository.updateProcessStatus(id, ProcessStatus.FAILED, ItemFailReason.TEMPORARY, NOW)
        savedItemRepository.changeCategory(id, Category.PLACE, NOW)
        val before = assertNotNull(savedItemRepository.findById(id))
        val later = NOW.plusSeconds(60)

        val updated = savedItemRepository.resetForRetry(id, later)

        val item = assertNotNull(savedItemRepository.findById(id))
        assertEquals(1, updated)
        assertEquals(ProcessStatus.PENDING, item.processStatus)
        assertNull(item.failCode)
        assertEquals(later, item.updatedAt)
        assertEquals(before.version, item.version)
        assertEquals(Category.PLACE, item.category)
        assertEquals(CategorySource.USER, item.categorySource)
        assertEquals("메모", item.memo)
    }

    @Test
    fun `정리 실패가 아닌 저장물은 다시 정리로 되돌리지 않는다`() {
        val id = savedItemRepository.insert(newItem()).id
        savedItemRepository.updateProcessStatus(id, ProcessStatus.DONE, null, NOW)

        val updated = savedItemRepository.resetForRetry(id, NOW)

        assertEquals(0, updated)
        assertEquals(ProcessStatus.DONE, savedItemRepository.findById(id)?.processStatus)
    }

    @Test
    fun `지운 저장물은 다시 정리로 되돌리지 않는다`() {
        val id = savedItemRepository.insert(newItem()).id
        savedItemRepository.updateProcessStatus(id, ProcessStatus.FAILED, ItemFailReason.TEMPORARY, NOW)
        savedItemRepository.delete(id, NOW)

        val updated = savedItemRepository.resetForRetry(id, NOW)

        assertEquals(0, updated)
        assertEquals(ProcessStatus.FAILED, savedItemRepository.findById(id)?.processStatus)
    }

    @Test
    fun `담은 경로와 가져온 곳을 저장하고 그대로 읽는다`() {
        val direct = savedItemRepository.insert(newItem()).id
        val batch = savedItemRepository.insert(
            newItem(hash = "b".repeat(64)).copy(saveRoute = SaveRoute.BATCH, importSource = ImportSource.KAKAO_TALK),
        ).id

        val items = listOf(direct, batch).map { assertNotNull(savedItemRepository.findById(it)) }
        assertEquals(listOf(SaveRoute.DIRECT, SaveRoute.BATCH), items.map { it.saveRoute })
        assertEquals(listOf(null, ImportSource.KAKAO_TALK), items.map { it.importSource })
    }

    @Test
    fun `담은 경로를 넣지 않는 이전 앱의 저장은 직접 담기로 남는다`() {
        val id = assertNotNull(
            jdbcTemplate.queryForObject(
                """
                insert into saved_item (
                    member_id, original_url, normalized_url, normalized_url_hash, platform, collect_level,
                    process_status, version, created_at, updated_at
                ) values (1, 'https://example.com/a', 'https://example.com/a', repeat('c', 64), 'OTHER', 'AUTO',
                    'PENDING', 0, now(), now())
                returning id
                """,
                Long::class.java,
            ),
        )

        val item = assertNotNull(savedItemRepository.findById(id))
        assertEquals(SaveRoute.DIRECT, item.saveRoute)
        assertNull(item.importSource)
    }

    private fun newItem(
        memberId: Long = 1,
        createdAt: Instant = NOW,
        hash: String = "a".repeat(64),
        memo: String? = null,
    ): SavedItem = SavedItem.create(
        memberId = memberId,
        originalUrl = "https://example.com/a?utm_source=x",
        normalizedUrl = "https://example.com/a",
        normalizedUrlHash = hash,
        platform = Platform.OTHER,
        collectLevel = CollectLevel.AUTO,
        memo = memo,
        now = createdAt,
    )

    private fun analysisResult(summary: String = "요약") = AnalysisResult(
        title = "제목",
        ogImageUrl = null,
        platform = Platform.BLOG,
        collectLevel = CollectLevel.AUTO,
        category = Category.PLACE,
        categorySource = CategorySource.AI,
        summary = summary,
        categoryData = mapOf("place_name" to "성수 카페"),
        promptVersion = "v1",
    )
}
