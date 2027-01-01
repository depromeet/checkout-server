package com.depromeet.checkout.infra.storage.postgresql.item

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.item.Category
import com.depromeet.checkout.core.item.ItemCard
import com.depromeet.checkout.core.item.ItemCollectionSummary
import com.depromeet.checkout.core.item.ItemCursor
import com.depromeet.checkout.core.item.ItemFilter
import com.depromeet.checkout.core.item.ItemListCondition
import com.depromeet.checkout.core.item.ProcessStatus
import com.depromeet.checkout.core.item.SavedItem
import com.depromeet.checkout.core.item.SavedItemInsertResult
import com.depromeet.checkout.core.item.SavedItemRepository
import com.depromeet.checkout.core.item.itemService
import com.depromeet.checkout.core.job.ProcessingJobRepository
import com.depromeet.checkout.core.link.CollectLevel
import com.depromeet.checkout.core.link.Platform
import com.depromeet.checkout.core.member.MemberRepository
import com.depromeet.checkout.infra.storage.postgresql.StorageTest
import com.depromeet.checkout.infra.storage.postgresql.transactionalProxy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.config.AutowireCapableBeanFactory
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** 현황(S-1) · 목록(S-2) · 인사이트(S-15)가 여러 번 나눠 읽어도 같은 시점의 값을 주는지. 읽는 사이 다른 커넥션이 저장물을 바꾼다. */
class ItemCollectionSnapshotTest : StorageTest() {
    @Autowired
    private lateinit var savedItemRepository: SavedItemRepository

    @Autowired
    private lateinit var jobRepository: ProcessingJobRepository

    @Autowired
    private lateinit var memberRepository: MemberRepository

    @Autowired
    private lateinit var beanFactory: AutowireCapableBeanFactory

    @Test
    fun `현황을 읽는 사이 정리가 끝나도 정리 중인 개수와 카테고리 개수는 같은 시점의 값이다`() {
        val itemId = pendingItem()
        val service = service(afterSummary = { finishElsewhere(itemId) })

        val during = service.summary(MEMBER)
        val after = service.summary(MEMBER)

        assertEquals(1L to 0L, during.inProgressCount to during.categories.sumOf { it.count })
        assertEquals(0L to 1L, after.inProgressCount to after.categories.sumOf { it.count })
    }

    @Test
    fun `목록을 읽는 사이 정리가 끝나도 카드와 개수는 같은 시점의 값이다`() {
        val itemId = pendingItem()
        val service = service(afterCards = { finishElsewhere(itemId) })

        val during = service.list(MEMBER, ItemFilter.ALL, cursor = null, size = 20)
        val after = service.list(MEMBER, ItemFilter.ALL, cursor = null, size = 20)

        assertEquals(0L to 0, during.count to during.items.size)
        assertEquals(1L to 1, after.count to after.items.size)
    }

    @Test
    fun `인사이트를 읽는 사이 저장물을 지워도 개수와 썸네일은 같은 시점의 값이다`() {
        val itemIds = List(3) { pendingItem("$it").also(::finishElsewhere) }
        val service = service(afterCounts = { deleteElsewhere(itemIds.first()) })

        val during = service.insight(MEMBER)
        val after = service.insight(MEMBER)

        assertEquals(3L to 3, during?.let { it.count to it.thumbnailUrls.size })
        assertNull(after)
    }

    private fun service(afterSummary: () -> Unit = {}, afterCards: () -> Unit = {}, afterCounts: () -> Unit = {}) =
        beanFactory.transactionalProxy(
            itemService(
                items = object : SavedItemRepository by savedItemRepository {
                    override fun findCollectionSummary(
                        memberId: Long,
                        recentLimit: Int,
                        includeUnfinished: Boolean,
                    ): ItemCollectionSummary =
                        savedItemRepository.findCollectionSummary(memberId, recentLimit, includeUnfinished)
                            .also { afterSummary() }

                    override fun findCards(
                        memberId: Long,
                        filter: ItemFilter,
                        after: ItemCursor?,
                        limit: Int,
                        condition: ItemListCondition,
                        fallenToEtc: Set<Long>,
                    ): List<ItemCard> =
                        savedItemRepository.findCards(memberId, filter, after, limit, condition, fallenToEtc)
                            .also { afterCards() }

                    override fun countByCategorySince(
                        memberId: Long,
                        since: Instant,
                        except: Set<Long>,
                    ): Map<Category, Long> = savedItemRepository.countByCategorySince(memberId, since, except)
                        .also { afterCounts() }
                },
                members = memberRepository,
                jobs = jobRepository,
                clock = FixedClock(NOW),
            ),
        )

    /** 정리를 끝내고 커밋한다. */
    private fun finishElsewhere(itemId: Long) = updateElsewhere(
        "update saved_item set process_status = ?, category = ?, category_source = 'AI', og_image_url = ? where id = ?",
        ProcessStatus.DONE.name,
        Category.PLACE.name,
        "https://example.com/image.png",
        itemId,
    )

    private fun deleteElsewhere(itemId: Long) =
        updateElsewhere("update saved_item set deleted_at = now() where id = ?", itemId)

    /** 다른 스레드(다른 커넥션)에서 바꾸고 커밋한다. */
    private fun updateElsewhere(sql: String, vararg args: Any) {
        CompletableFuture.runAsync { jdbcTemplate.update(sql, *args) }.get(10, TimeUnit.SECONDS)
    }

    private fun pendingItem(path: String = "a"): Long {
        val item = SavedItem.create(
            memberId = MEMBER,
            originalUrl = "https://example.com/$path",
            normalizedUrl = "https://example.com/$path",
            normalizedUrlHash = path.padStart(64, '0'),
            platform = Platform.OTHER,
            collectLevel = CollectLevel.AUTO,
            memo = null,
            now = NOW,
        )
        return (savedItemRepository.insert(item) as SavedItemInsertResult.Inserted).id
    }

    companion object {
        private const val MEMBER = 1L
    }
}
