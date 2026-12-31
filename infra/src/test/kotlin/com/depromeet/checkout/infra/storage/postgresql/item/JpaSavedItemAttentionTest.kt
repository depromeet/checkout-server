package com.depromeet.checkout.infra.storage.postgresql.item

import com.depromeet.checkout.core.item.AttentionGroup
import com.depromeet.checkout.core.item.Category
import com.depromeet.checkout.core.item.CategorySource
import com.depromeet.checkout.core.item.ItemAttentionCounts
import com.depromeet.checkout.core.item.ItemCursor
import com.depromeet.checkout.core.item.ItemFailReason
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
import kotlin.test.assertTrue

/** 확인이 필요한 정보(S-13) 쿼리. 묶음 기준이 [SavedItem.attentionGroup] 과 같은지, 지우지 않은 내 것만 보는지, 순서와 이어 받기를 본다. */
class JpaSavedItemAttentionTest : StorageTest() {
    @Autowired
    private lateinit var savedItemRepository: SavedItemRepository

    private var sequence = 0

    @Test
    fun `모든 상태 조합에서 묶음과 개수와 이어 받기가 SavedItem 의 판정과 같다`() {
        val ids = combinations()
        val expected = savedItemRepository.findByIds(ids).groupBy({ it.attentionGroup() }, { it.id!! })

        for (group in AttentionGroup.entries) {
            val inGroup = expected.getValue(group).sortedDescending()

            assertTrue(inGroup.size > 1)
            assertEquals(inGroup, find(group))
            assertEquals(inGroup.drop(1), find(group, after = ItemCursor(NOW, inGroup.first())))
        }
        assertEquals(
            ItemAttentionCounts(
                retry = expected.getValue(AttentionGroup.RETRY).size.toLong(),
                memo = expected.getValue(AttentionGroup.MEMO).size.toLong(),
            ),
            savedItemRepository.countAttention(MEMBER),
        )
    }

    @Test
    fun `지운 저장물과 다른 회원의 저장물은 목록과 개수에 없다`() {
        val mine = failed()
        savedItemRepository.delete(failed(), NOW)
        failed(memberId = OTHER_MEMBER)

        assertEquals(listOf(mine), find(AttentionGroup.RETRY))
        assertEquals(ItemAttentionCounts(retry = 1, memo = 0), savedItemRepository.countAttention(MEMBER))
    }

    @Test
    fun `저장한 시각이 최근인 것부터 주고 커서 뒤부터 개수만큼 이어 준다`() {
        val oldest = failed(savedAt = NOW)
        val lowerId = failed(savedAt = NOW.plusSeconds(10))
        val higherId = failed(savedAt = NOW.plusSeconds(10))
        val newest = failed(savedAt = NOW.plusSeconds(20))

        val first = find(AttentionGroup.RETRY, limit = 2)
        val second = find(AttentionGroup.RETRY, ItemCursor(NOW.plusSeconds(10), higherId), limit = 2)

        assertEquals(listOf(newest, higherId), first)
        assertEquals(listOf(lowerId, oldest), second)
    }

    private fun find(group: AttentionGroup, after: ItemCursor? = null, limit: Int = 500) =
        savedItemRepository.findAttentionItems(MEMBER, group, after, limit).map { it.id }

    private fun combinations(): List<Long> = ProcessStatus.entries.flatMap { status ->
        (ItemFailReason.entries + null).flatMap { failCode ->
            CollectLevel.entries.flatMap { collectLevel ->
                listOf(null, CategorySource.AI, CategorySource.USER).flatMap { source ->
                    listOf(null, "메모").map { memo -> item(status, failCode, collectLevel, source, memo) }
                }
            }
        }
    }

    private fun failed(memberId: Long = MEMBER, savedAt: Instant = NOW) = item(
        ProcessStatus.FAILED,
        ItemFailReason.TEMPORARY,
        CollectLevel.AUTO,
        CategorySource.AI,
        memo = null,
        memberId,
        savedAt,
    )

    private fun item(
        status: ProcessStatus,
        failCode: ItemFailReason?,
        collectLevel: CollectLevel,
        source: CategorySource?,
        memo: String?,
        memberId: Long = MEMBER,
        savedAt: Instant = NOW,
    ): Long {
        val number = ++sequence
        val url = "https://blog.example.com/$number"
        val id = savedItemRepository.insert(
            SavedItem.create(
                memberId = memberId,
                originalUrl = url,
                normalizedUrl = url,
                normalizedUrlHash = number.toString(16).padStart(64, '0'),
                platform = Platform.BLOG,
                collectLevel = collectLevel,
                memo = memo,
                now = savedAt,
            ),
        ).id
        jdbcTemplate.update(
            "update saved_item set process_status = ?, fail_code = ?, category = ?, category_source = ?, updated_at = ? where id = ?",
            status.name,
            failCode?.name,
            source?.let { Category.ETC.name },
            source?.name,
            Timestamp.from(savedAt),
            id,
        )
        return id
    }

    companion object {
        private const val MEMBER = 1L
        private const val OTHER_MEMBER = 2L
    }
}
