package com.depromeet.checkout.infra.storage.postgresql.item

import com.depromeet.checkout.core.item.Category
import com.depromeet.checkout.core.item.CategorySource
import com.depromeet.checkout.core.item.ItemFailReason
import com.depromeet.checkout.core.item.ProcessStatus
import com.depromeet.checkout.core.item.SavedItem
import com.depromeet.checkout.core.item.SavedItemRepository
import com.depromeet.checkout.core.link.CollectLevel
import com.depromeet.checkout.core.link.Platform
import com.depromeet.checkout.infra.storage.postgresql.StorageTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.core.io.ClassPathResource
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** V20 이 이미 정리에 실패해 있던 저장물을 기타로 옮기는지 본다. 스키마를 바꾸지 않는 UPDATE 하나라, 저장물을 만든 뒤 파일의 SQL 을 다시 실행한다. */
class FailedItemToEtcMigrationTest : StorageTest() {
    @Autowired
    private lateinit var savedItemRepository: SavedItemRepository

    @Test
    fun `카테고리가 없는 정리 실패 저장물을 AI 가 고른 기타로 옮기고 실패 원인과 메모는 그대로 둔다`() {
        val ids = ItemFailReason.entries.map { reason -> item(ProcessStatus.FAILED, reason) }

        val moved = migrate()

        assertEquals(ids.size, moved)
        ids.zip(ItemFailReason.entries).forEach { (id, reason) ->
            val saved = assertNotNull(savedItemRepository.findById(id))
            assertEquals(Category.ETC to CategorySource.AI, saved.category to saved.categorySource)
            assertEquals(ProcessStatus.FAILED to reason, saved.processStatus to saved.failCode)
            assertEquals("메모", saved.memo)
            assertEquals(1, saved.version)
        }
    }

    @Test
    fun `직접 고른 카테고리와 정리 실패가 아닌 저장물과 지운 저장물은 옮기지 않는다`() {
        val chosen = item(ProcessStatus.FAILED, ItemFailReason.TEMPORARY)
        savedItemRepository.changeCategory(chosen, Category.PLACE, NOW)
        val others = listOf(ProcessStatus.PENDING, ProcessStatus.PROCESSING, ProcessStatus.DONE).map { item(it) }
        val deleted = item(ProcessStatus.FAILED, ItemFailReason.TEMPORARY).also { savedItemRepository.delete(it, NOW) }

        val moved = migrate()

        assertEquals(0, moved)
        val saved = savedItemRepository.findById(chosen)!!
        assertEquals(Category.PLACE to CategorySource.USER, saved.category to saved.categorySource)
        (others + deleted).forEach { assertNull(savedItemRepository.findById(it)!!.category) }
    }

    private fun migrate(): Int = jdbcTemplate.update(
        ClassPathResource("db/migration/V20__move_failed_items_to_etc.sql").getContentAsString(Charsets.UTF_8),
    )

    private var sequence = 0

    private fun item(status: ProcessStatus, reason: ItemFailReason? = null): Long {
        val number = ++sequence
        val id = savedItemRepository.insert(
            SavedItem.create(
                memberId = 1,
                originalUrl = "https://example.com/$number",
                normalizedUrl = "https://example.com/$number",
                normalizedUrlHash = number.toString().padStart(64, '0'),
                platform = Platform.OTHER,
                collectLevel = CollectLevel.AUTO,
                memo = "메모",
                now = NOW,
            ),
        ).id
        savedItemRepository.updateProcessStatus(id, status, reason, NOW)
        return id
    }
}
