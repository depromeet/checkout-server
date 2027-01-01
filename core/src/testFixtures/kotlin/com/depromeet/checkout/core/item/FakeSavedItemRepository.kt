package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.image.ImageKey
import java.time.Instant
import java.util.UUID

/**
 * 메모리에 저장하는 [SavedItemRepository]. 실제 구현(JpaSavedItemRepository)의 번호 발급, 부분 유일 제약(회원 · URL 해시,
 * 지우지 않은 것), 조건부 UPDATE 의 조건과 갱신 행 수를 따른다.
 */
class FakeSavedItemRepository : SavedItemRepository {
    private val items = linkedMapOf<Long, SavedItem>()
    private val keywords = mutableMapOf<Long, List<SavedItemKeyword>>()
    private val embeddings = mutableMapOf<Long, SavedItemEmbedding>()

    /** 잠그고 읽은([findByIdLocked]) 저장물 ID. 테스트가 잠금 읽기를 썼는지 확인할 때 본다. */
    val lockedIds = mutableListOf<Long>()
    private var nextId = 1L

    /** [findEmbeddings] 가 벡터를 읽은 직후에 부른다. 읽은 뒤 그사이 저장물이 지워지는 경합을 흉내 낸다. */
    var afterFindEmbeddings: (() -> Unit)? = null

    /** [updateProcessStatus] 가 갱신하기 직전에 부른다. 처리 상태를 바꾸는 순간 다른 저장소의 상태(만든 작업 등)를 볼 때 쓴다. */
    var beforeUpdateProcessStatus: ((id: Long, status: ProcessStatus) -> Unit)? = null

    /** [changeCategory] 가 갱신하기 직전에 부른다. 서비스가 읽은 뒤 그사이 저장물이 지워지거나 정리 상태가 바뀌는 경합을 흉내 낸다. */
    var beforeChangeCategory: ((id: Long) -> Unit)? = null

    override fun insert(item: SavedItem): SavedItemInsertResult {
        require(item.id == null && item.categoryData == null) { "새 저장물만 삽입한다" }
        items.values.firstOrNull {
            item.imageId == null &&
                it.memberId == item.memberId &&
                it.normalizedUrlHash == item.normalizedUrlHash &&
                it.deletedAt == null
        }?.let { return SavedItemInsertResult.AlreadySaved(it.id!!) }
        check(item.imageId == null || items.values.none { it.imageId == item.imageId }) { "이미지 하나는 저장물 하나에만 쓴다" }
        val saved = item.copy(id = nextId++, version = 0, updatedAt = item.createdAt)
        items[saved.id!!] = saved
        return SavedItemInsertResult.Inserted(saved.id)
    }

    override fun findById(id: Long): SavedItem? = items[id]

    override fun findByIds(ids: Collection<Long>): List<SavedItem> = ids.toSet().mapNotNull { items[it] }

    override fun findMemberState(memberId: Long): MemberItemState {
        val alive = items.values.filter { it.memberId == memberId && it.isAlive() }
        return MemberItemState(
            hasItems = alive.isNotEmpty(),
            hasProcessingItems = alive.any { it.processStatus in SavedItem.BEING_PROCESSED },
        )
    }

    override fun findByIdLocked(id: Long): SavedItem? {
        lockedIds += id
        return findById(id)
    }

    override fun findActiveByUrlHash(memberId: Long, normalizedUrlHash: String): SavedItem? = items.values.firstOrNull {
        it.memberId == memberId && it.normalizedUrlHash == normalizedUrlHash && it.deletedAt == null
    }

    override fun findActiveUrlHashes(memberId: Long, normalizedUrlHashes: Set<String>): Set<String> = items.values
        .filter { it.memberId == memberId && it.deletedAt == null }
        .mapNotNull { it.normalizedUrlHash }
        .filter { it in normalizedUrlHashes }
        .toSet()

    override fun countCreatedSince(memberIds: Collection<Long>, since: Instant): Long = items.values.count {
        it.imageId == null && it.memberId in memberIds && !it.createdAt.isBefore(since)
    }.toLong()

    override fun saveAnalysisResult(id: Long, expectedVersion: Long, result: AnalysisResult, now: Instant): Int =
        update(id, { it.version == expectedVersion && it.deletedAt == null }) {
            it.copy(
                title = result.title,
                ogImageUrl = result.ogImageUrl,
                platform = result.platform,
                collectLevel = result.collectLevel,
                category = result.category,
                categorySource = result.categorySource,
                summary = result.summary,
                categoryData = result.categoryData,
                promptVersion = result.promptVersion,
                version = it.version + 1,
                updatedAt = now,
            )
        }

    override fun changeCategory(id: Long, category: Category, now: Instant): Int {
        beforeChangeCategory?.invoke(id)
        return update(id, { it.deletedAt == null && it.processStatus in SavedItem.CATEGORY_CHANGEABLE }) {
            it.copy(
                category = category,
                categorySource = CategorySource.USER,
                categoryData = it.categoryData.takeIf { _ -> it.category == category },
                version = it.version + 1,
                updatedAt = now,
            )
        }
    }

    override fun updateProcessStatus(id: Long, status: ProcessStatus, failCode: ItemFailReason?, now: Instant): Int {
        beforeUpdateProcessStatus?.invoke(id, status)
        return update(id, { it.deletedAt == null }) {
            it.copy(processStatus = status, failCode = failCode, updatedAt = now)
        }
    }

    override fun failProcessing(id: Long, reason: ItemFailReason, now: Instant): Int {
        beforeUpdateProcessStatus?.invoke(id, ProcessStatus.FAILED)
        return update(id, { it.deletedAt == null }) { it.failed(reason, now) }
    }

    /** 정리 실패로 바꾸고, 카테고리가 없으면 AI 가 고른 기타로 둔다. */
    private fun SavedItem.failed(reason: ItemFailReason, now: Instant): SavedItem {
        val failed = copy(processStatus = ProcessStatus.FAILED, failCode = reason, updatedAt = now)
        if (category != null) return failed
        return failed.copy(category = Category.ETC, categorySource = CategorySource.AI, version = version + 1)
    }

    override fun replaceKeywords(savedItemId: Long, keywords: List<String>, now: Instant): List<SavedItemKeyword> {
        val replaced = keywords.distinct().mapIndexed { index, keyword ->
            SavedItemKeyword(savedItemId, keyword, index, now)
        }
        this.keywords[savedItemId] = replaced
        return replaced
    }

    override fun findKeywords(savedItemId: Long): List<SavedItemKeyword> = keywords[savedItemId].orEmpty()

    override fun saveEmbedding(embedding: SavedItemEmbedding): Boolean {
        val existing = embeddings[embedding.savedItemId]
        if (existing != null && existing.savedItemVersion >= embedding.savedItemVersion) return false
        embeddings[embedding.savedItemId] = embedding
        return true
    }

    override fun findEmbedding(savedItemId: Long): SavedItemEmbedding? = embeddings[savedItemId]

    override fun deleteEmbeddingUpTo(savedItemId: Long, savedItemVersion: Long): Boolean {
        val existing = embeddings[savedItemId] ?: return false
        if (existing.savedItemVersion > savedItemVersion) return false
        embeddings.remove(savedItemId)
        return true
    }

    override fun findEmbeddings(memberId: Long): List<SavedItemEmbedding> = embeddings.values.filter {
        it.memberId == memberId &&
            items[it.savedItemId]?.let { item -> item.memberId == memberId && item.deletedAt == null } == true
    }.also { afterFindEmbeddings?.invoke() }

    override fun findCollectionSummary(
        memberId: Long,
        recentLimit: Int,
        includeUnfinished: Boolean,
    ): ItemCollectionSummary {
        val condition = ItemListCondition(includeUnfinished)
        val unconfirmed = collection(memberId, ItemFilter.UNCONFIRMED, condition)
        val thumbnail = unconfirmed.firstOrNull { it.hasThumbnail() }
        return ItemCollectionSummary(
            totalCount = countCards(memberId, ItemFilter.ALL, condition),
            unconfirmedCount = unconfirmed.size.toLong(),
            bookmarkedCount = countCards(memberId, ItemFilter.BOOKMARKED, condition),
            recent = findCards(memberId, ItemFilter.ALL, after = null, limit = recentLimit, condition),
            unconfirmedLastSavedAt = unconfirmed.firstOrNull()?.createdAt,
            unconfirmedThumbnailUrl = thumbnail?.ogImageUrl,
            unconfirmedThumbnailImageId = thumbnail?.imageId,
            unconfirmedThumbnailKey = thumbnail?.shownThumbnailKey,
            inProgressCount = items.values.count {
                it.memberId == memberId && it.isAlive() && it.processStatus in SavedItem.BEING_PROCESSED
            }.toLong(),
        )
    }

    override fun findCategoryCounts(memberId: Long, except: Set<Long>): List<ItemCategoryCount> =
        categorized(memberId, except)
            .groupBy { it.category!! }
            .map { (category, items) ->
                ItemCategoryCount(category, items.size.toLong(), items.firstOrNull { it.hasThumbnail() })
            }

    override fun countByCategorySince(memberId: Long, since: Instant, except: Set<Long>): Map<Category, Long> =
        categorized(memberId, except).filter { it.createdAt >= since }
            .groupingBy { it.category!! }.eachCount().mapValues { it.value.toLong() }

    override fun findRecentWithThumbnail(
        memberId: Long,
        category: Category,
        since: Instant,
        except: Set<Long>,
        limit: Int,
    ): List<SavedItem> = categorized(memberId, except)
        .filter { it.createdAt >= since && it.category == category && it.hasThumbnail() }
        .take(limit)

    /** 카테고리별로 세는 저장물. 순서는 [collection] 과 같다. */
    private fun categorized(memberId: Long, except: Set<Long>) =
        collection(memberId, ItemFilter.ALL, ItemListCondition())
            .filter { it.category != null && it.id !in except }

    override fun findAttentionItems(
        memberId: Long,
        group: AttentionGroup,
        after: ItemCursor?,
        limit: Int,
        batchId: Long?,
    ): List<SavedItem> = items.values
        .filter { it.memberId == memberId && it.isAlive() && it.attentionGroup() == group }
        .filter { batchId == null || it.importBatchId == batchId }
        .sortedWith(compareByDescending<SavedItem> { it.createdAt }.thenByDescending { it.id })
        .filter {
            after == null ||
                it.createdAt < after.savedAt ||
                (it.createdAt == after.savedAt && it.id!! < after.id)
        }
        .take(limit)

    override fun findUnfinishedIdsInBatch(memberId: Long, batchId: Long): List<Long> =
        inBatch(memberId, batchId).filter { it.processStatus in SavedItem.BEING_PROCESSED }.map { it.id!! }

    override fun countFailedInBatch(memberId: Long, batchId: Long): Long =
        inBatch(memberId, batchId).count { it.processStatus == ProcessStatus.FAILED }.toLong()

    private fun inBatch(memberId: Long, batchId: Long) =
        items.values.filter { it.memberId == memberId && it.importBatchId == batchId && it.isAlive() }

    override fun countAttention(memberId: Long, batchId: Long?): ItemAttentionCounts {
        val groups = items.values
            .filter { it.memberId == memberId && it.isAlive() && (batchId == null || it.importBatchId == batchId) }
            .mapNotNull { it.attentionGroup() }
        return ItemAttentionCounts(
            retry = groups.count { it == AttentionGroup.RETRY }.toLong(),
            memo = groups.count { it == AttentionGroup.MEMO }.toLong(),
        )
    }

    override fun findCards(
        memberId: Long,
        filter: ItemFilter,
        after: ItemCursor?,
        limit: Int,
        condition: ItemListCondition,
        fallenToEtc: Set<Long>,
    ): List<ItemCard> = collection(memberId, filter, condition, fallenToEtc)
        .filter {
            after == null ||
                it.createdAt < after.savedAt ||
                (it.createdAt == after.savedAt && it.id!! < after.id)
        }
        .take(limit)
        .map { ItemCard.of(it) }

    override fun countCards(
        memberId: Long,
        filter: ItemFilter,
        condition: ItemListCondition,
        fallenToEtc: Set<Long>,
    ): Long = collection(memberId, filter, condition, fallenToEtc).size.toLong()

    /** 실제 구현과 같은 컬렉션 기준([SavedItem.isInCollection], 지우지 않음, 회원) · 고른 조건과 순서(저장 시각, ID 내림차순). */
    private fun collection(
        memberId: Long,
        filter: ItemFilter,
        condition: ItemListCondition,
        fallenToEtc: Set<Long> = emptySet(),
    ) = items.values
        .filter { it.memberId == memberId && it.deletedAt == null && it.isInCollection(condition.includeUnfinished) }
        .filter {
            when (filter) {
                ItemFilter.ALL -> true
                ItemFilter.UNCONFIRMED -> it.confirmedAt == null
                ItemFilter.BOOKMARKED -> it.bookmarkedAt != null
            }
        }
        .filter { condition.itemType == null || ItemType.of(it.imageId) == condition.itemType }
        .filter { condition.confirmed == null || (it.confirmedAt != null) == condition.confirmed }
        .filter {
            val category = if (it.id in fallenToEtc) Category.ETC else it.category
            condition.category == null ||
                (category == condition.category && it.processStatus in SavedItem.COLLECTED_WITH_CATEGORY)
        }
        .sortedWith(compareByDescending<SavedItem> { it.createdAt }.thenByDescending { it.id })

    override fun startProcessing(id: Long, now: Instant): Int =
        update(id, { it.deletedAt == null && it.processStatus == ProcessStatus.PENDING }) {
            it.copy(processStatus = ProcessStatus.PROCESSING, failCode = null, updatedAt = now)
        }

    override fun findProcessingIds(limit: Int): List<Long> = items.values
        .filter { it.deletedAt == null && it.processStatus == ProcessStatus.PROCESSING }
        .mapNotNull { it.id }
        .sorted()
        .take(limit)

    override fun failByDeadline(id: Long, now: Instant): Int =
        update(id, { it.deletedAt == null && it.processStatus != ProcessStatus.DONE }) {
            it.failed(ItemFailReason.TEMPORARY, now)
        }

    override fun findPendingIdsAfter(afterId: Long, limit: Int): List<Long> =
        idsAfter(afterId, limit) { it.processStatus == ProcessStatus.PENDING }

    override fun findIdsWithoutFreshEmbeddingAfter(afterId: Long, limit: Int): List<Long> = idsAfter(afterId, limit) {
        it.processStatus == ProcessStatus.DONE &&
            (embeddings[it.id]?.let { v -> v.savedItemVersion < it.version } ?: it.hasEmbeddingContent())
    }

    private fun idsAfter(afterId: Long, limit: Int, condition: (SavedItem) -> Boolean): List<Long> = items.values
        .filter { it.isAlive() && it.id!! > afterId && condition(it) }
        .mapNotNull { it.id }
        .sorted()
        .take(limit)

    private val images = linkedMapOf<UUID, ItemImage>()

    override fun insertImage(image: ItemImage) {
        check(images.putIfAbsent(image.id, image) == null) { "이미 있는 이미지다" }
    }

    override fun findImage(id: UUID): ItemImage? = images[id]

    override fun findImages(ids: Set<UUID>): List<ItemImage> = ids.mapNotNull { images[it] }

    override fun findUsedImageIds(imageIds: Set<UUID>): Set<UUID> =
        items.values.mapNotNull { it.imageId }.filter { it in imageIds }.toSet()

    override fun findActiveImageHashes(memberId: Long, contentHashes: Set<String>): Set<String> =
        contentHashes.filter { findActiveByImageHash(memberId, it) != null }.toSet()

    override fun findImageKeys(ids: Collection<UUID>): Map<UUID, ImageKey> =
        ids.toSet().mapNotNull { images[it] }.associate { it.id to it.key }

    override fun findByImageId(imageId: UUID): SavedItem? = items.values.firstOrNull { it.imageId == imageId }

    override fun findActiveByImageHash(memberId: Long, contentHash: String): SavedItem? = items.values.firstOrNull {
        it.memberId == memberId && it.isAlive() && images[it.imageId]?.contentHash == contentHash
    }

    override fun countImagesCreatedSince(memberIds: Collection<Long>, since: Instant): Long = items.values.count {
        it.imageId != null && it.memberId in memberIds && !it.createdAt.isBefore(since)
    }.toLong()

    override fun findRemovableImages(uploadedBefore: Instant, limit: Int): List<ItemImage> = images.values.filter {
        val item = findByImageId(it.id)
        if (item == null) it.createdAt < uploadedBefore else !item.isAlive()
    }.sortedBy { it.createdAt }.take(limit)

    override fun findImagesOf(memberId: Long): List<ItemImage> = images.values.filter { it.memberId == memberId }

    override fun deleteImage(id: UUID) {
        images.remove(id)
    }

    override fun assignThumbnailKey(id: Long, key: ImageKey): ImageKey? {
        update(id, { it.isAlive() && it.thumbnailKey == null }) { it.copy(thumbnailKey = key) }
        return items[id]?.takeIf { it.isAlive() }?.thumbnailKey
    }

    override fun clearThumbnailKey(id: Long) {
        update(id, { true }) { it.copy(thumbnailKey = null) }
    }

    override fun restoreRemovableThumbnailKey(id: Long, key: ImageKey) {
        update(id, { !it.isAlive() }) { it.copy(thumbnailKey = key) }
    }

    override fun findRemovableThumbnails(limit: Int): List<ItemThumbnail> =
        thumbnails { !it.isAlive() }.sortedBy { it.savedItemId }.take(limit)

    override fun findThumbnailsOf(memberId: Long): List<ItemThumbnail> = thumbnails { it.memberId == memberId }

    private fun thumbnails(condition: (SavedItem) -> Boolean): List<ItemThumbnail> =
        items.values.filter(condition).mapNotNull { item -> item.thumbnailKey?.let { ItemThumbnail(item.id!!, it) } }

    /** 테스트 확인용. 지운 것을 포함한 모든 저장물. */
    fun all(): List<SavedItem> = items.values.toList()

    override fun confirm(id: Long, now: Instant): Int =
        update(id, { it.deletedAt == null && it.confirmedAt == null }) { it.copy(confirmedAt = now) }

    override fun bookmark(id: Long, now: Instant): Int =
        update(id, { it.deletedAt == null && it.bookmarkedAt == null }) { it.copy(bookmarkedAt = now) }

    override fun unbookmark(id: Long): Int =
        update(id, { it.deletedAt == null && it.bookmarkedAt != null }) { it.copy(bookmarkedAt = null) }

    override fun addView(id: Long, now: Instant): Int {
        val countedBefore = now.minus(SavedItem.VIEW_COUNT_INTERVAL)
        return update(id, { it.deletedAt == null && it.lastViewedAt?.isBefore(countedBefore) != false }) {
            it.copy(viewCount = it.viewCount + 1, lastViewedAt = now)
        }
    }

    /** 테스트 준비용. 저장소 계약을 거치지 않고 [item] 을 그대로 넣는다. ID 가 없으면 새로 매긴다. */
    fun put(item: SavedItem): SavedItem {
        val saved = item.copy(id = item.id ?: nextId++)
        nextId = maxOf(nextId, saved.id!! + 1)
        items[saved.id] = saved
        return saved
    }

    private fun update(id: Long, condition: (SavedItem) -> Boolean, change: (SavedItem) -> SavedItem): Int {
        val item = items[id]?.takeIf(condition) ?: return 0
        items[id] = change(item)
        return 1
    }

    override fun delete(id: Long, now: Instant): Int {
        val deleted = update(id, { it.deletedAt == null }) { it.copy(deletedAt = now) }
        if (deleted == 1) embeddings.remove(id)
        return deleted
    }

    override fun fallBackToEtc(id: Long, now: Instant): Int = update(id, {
        it.deletedAt == null && it.isAutoClassifyTarget()
    }) {
        it.copy(
            category = Category.ETC,
            categorySource = CategorySource.AI,
            categoryData = null,
            version = it.version + 1,
            updatedAt = now,
        )
    }

    override fun updateMemo(id: Long, memo: String?, now: Instant): Int =
        update(id, { it.deletedAt == null && it.processStatus in SavedItem.MEMO_EDITABLE && it.memo != memo }) {
            it.copy(
                memo = memo,
                memoWrittenAt = if (memo != null) now else it.memoWrittenAt,
                version = it.version + 1,
                updatedAt = now,
            )
        }

    override fun countImportItems(memberId: Long): ImportCounts {
        val mine = items.values.filter { it.memberId == memberId && it.deletedAt == null }
        return ImportCounts(
            all = mine.count { it.isInImportList(ImportFilter.ALL) }.toLong(),
            unclassified = mine.count { it.isInImportList(ImportFilter.UNCLASSIFIED) }.toLong(),
        )
    }

    override fun findImportItems(
        memberId: Long,
        filter: ImportFilter,
        after: ItemCursor?,
        limit: Int,
    ): List<SavedItem> = items.values
        .filter { it.memberId == memberId && it.deletedAt == null && it.isInImportList(filter) }
        .sortedWith(compareByDescending<SavedItem> { it.createdAt }.thenByDescending { it.id })
        .filter {
            after == null ||
                it.createdAt < after.savedAt ||
                (it.createdAt == after.savedAt && it.id!! < after.id)
        }
        .take(limit)

    override fun findPendingIds(memberId: Long): List<Long> = items.values
        .filter { it.memberId == memberId && it.deletedAt == null && it.processStatus == ProcessStatus.PENDING }
        .map { it.id!! }

    override fun findMineByIds(memberId: Long, ids: Collection<Long>): List<SavedItem> =
        ids.toSet().mapNotNull { items[it]?.takeIf { item -> item.memberId == memberId && item.deletedAt == null } }

    override fun resetForRetry(id: Long, now: Instant): Int =
        update(id, { it.deletedAt == null && it.processStatus == ProcessStatus.FAILED }) {
            it.copy(processStatus = ProcessStatus.PENDING, failCode = null, updatedAt = now)
        }

    override fun findIdsIncludingDeleted(memberId: Long): List<Long> =
        items.values.filter { it.memberId == memberId }.map { it.id!! }

    override fun purge(memberId: Long): Int {
        val ids = findIdsIncludingDeleted(memberId)
        ids.forEach {
            items.remove(it)
            keywords.remove(it)
            embeddings.remove(it)
        }
        return ids.size
    }
}
