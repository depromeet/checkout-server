package com.depromeet.checkout.infra.storage.postgresql.item

import com.depromeet.checkout.core.image.ImageKey
import com.depromeet.checkout.core.item.AnalysisResult
import com.depromeet.checkout.core.item.AttentionGroup
import com.depromeet.checkout.core.item.Category
import com.depromeet.checkout.core.item.CategorySource
import com.depromeet.checkout.core.item.ImportCounts
import com.depromeet.checkout.core.item.ImportFilter
import com.depromeet.checkout.core.item.ItemAttentionCounts
import com.depromeet.checkout.core.item.ItemCard
import com.depromeet.checkout.core.item.ItemCategoryCount
import com.depromeet.checkout.core.item.ItemCollectionSummary
import com.depromeet.checkout.core.item.ItemCursor
import com.depromeet.checkout.core.item.ItemFailReason
import com.depromeet.checkout.core.item.ItemFilter
import com.depromeet.checkout.core.item.ItemImage
import com.depromeet.checkout.core.item.ItemListCondition
import com.depromeet.checkout.core.item.ItemThumbnail
import com.depromeet.checkout.core.item.ItemType
import com.depromeet.checkout.core.item.MemberItemState
import com.depromeet.checkout.core.item.ProcessStatus
import com.depromeet.checkout.core.item.SavedItem
import com.depromeet.checkout.core.item.SavedItemEmbedding
import com.depromeet.checkout.core.item.SavedItemInsertResult
import com.depromeet.checkout.core.item.SavedItemKeyword
import com.depromeet.checkout.core.item.SavedItemRepository
import com.depromeet.checkout.core.link.CollectLevel
import jakarta.persistence.EntityManager
import org.springframework.data.domain.Limit
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

@Repository
class JpaSavedItemRepository(
    private val savedItemJpaRepository: SavedItemJpaRepository,
    private val keywordJpaRepository: SavedItemKeywordJpaRepository,
    private val embeddingJpaRepository: SavedItemEmbeddingJpaRepository,
    private val collectionJpaRepository: SavedItemCollectionJpaRepository,
    private val importJpaRepository: SavedItemImportJpaRepository,
    private val attentionJpaRepository: SavedItemAttentionJpaRepository,
    private val batchJpaRepository: SavedItemBatchJpaRepository,
    private val imageJpaRepository: ItemImageJpaRepository,
    private val entityManager: EntityManager,
) : SavedItemRepository {
    /** 새 저장물만 받는다. 분석 결과(카테고리·상세 정보 등)는 [saveAnalysisResult] 로 채운다. */
    @Transactional
    override fun insert(item: SavedItem): SavedItemInsertResult {
        require(item.id == null && item.categoryData == null) { "새 저장물만 삽입한다" }
        val insertedId = savedItemJpaRepository.insertIfAbsent(
            memberId = item.memberId,
            originalUrl = item.originalUrl,
            normalizedUrl = item.normalizedUrl,
            normalizedUrlHash = item.normalizedUrlHash,
            platform = item.platform.name,
            collectLevel = item.collectLevel.name,
            memo = item.memo,
            memoWrittenAt = item.memoWrittenAt,
            title = item.title,
            ogImageUrl = item.ogImageUrl,
            videoStartSeconds = item.videoStartSeconds,
            processStatus = item.processStatus.name,
            category = item.category?.name,
            categorySource = item.categorySource?.name,
            now = item.createdAt,
            imageId = item.imageId,
            saveRoute = item.saveRoute.name,
            importSource = item.importSource?.name,
            importBatchId = item.importBatchId,
        )
        if (insertedId != null) return SavedItemInsertResult.Inserted(insertedId)

        val urlHash = checkNotNull(item.normalizedUrlHash) { "이미지 저장물은 같은 링크로 충돌하지 않는다" }
        val existingId = checkNotNull(savedItemJpaRepository.findActiveId(item.memberId, urlHash)) {
            "삽입이 충돌했는데 기존 저장물이 없다. 그 사이 삭제됐다. memberId=${item.memberId}"
        }
        return SavedItemInsertResult.AlreadySaved(existingId)
    }

    override fun findById(id: Long): SavedItem? = savedItemJpaRepository.findById(id).orElse(null)?.toDomain()

    /** 이 트랜잭션에서 이미 읽은 엔티티면 잠금 조회도 그때 값을 그대로 주므로, 잠근 뒤 DB 에서 새로 읽는다. */
    override fun findByIdLocked(id: Long): SavedItem? =
        savedItemJpaRepository.lockById(id)?.also(entityManager::refresh)?.toDomain()

    override fun findByIds(ids: Collection<Long>): List<SavedItem> {
        if (ids.isEmpty()) return emptyList()
        return savedItemJpaRepository.findAllById(ids).map { it.toDomain() }
    }

    override fun findMemberState(memberId: Long): MemberItemState = MemberItemState(
        hasItems = savedItemJpaRepository.existsAlive(memberId),
        hasProcessingItems = savedItemJpaRepository.existsAliveIn(memberId, SavedItem.BEING_PROCESSED),
    )

    override fun findActiveByUrlHash(memberId: Long, normalizedUrlHash: String): SavedItem? =
        savedItemJpaRepository.findByMemberIdAndNormalizedUrlHashAndDeletedAtIsNull(
            memberId,
            normalizedUrlHash,
        )?.toDomain()

    override fun findActiveUrlHashes(memberId: Long, normalizedUrlHashes: Set<String>): Set<String> =
        if (normalizedUrlHashes.isEmpty()) {
            emptySet()
        } else {
            savedItemJpaRepository.findActiveUrlHashes(memberId, normalizedUrlHashes).toSet()
        }

    override fun countCreatedSince(memberIds: Collection<Long>, since: Instant): Long =
        savedItemJpaRepository.countCreatedSince(memberIds, since)

    @Transactional
    override fun saveAnalysisResult(id: Long, expectedVersion: Long, result: AnalysisResult, now: Instant): Int =
        savedItemJpaRepository.updateAnalysisResult(
            id = id,
            expectedVersion = expectedVersion,
            title = result.title,
            ogImageUrl = result.ogImageUrl,
            platform = result.platform,
            collectLevel = result.collectLevel,
            category = result.category,
            categorySource = result.categorySource,
            summary = result.summary,
            categoryData = result.categoryData,
            promptVersion = result.promptVersion,
            now = now,
        )

    @Transactional
    override fun changeCategory(id: Long, category: Category, now: Instant): Int =
        savedItemJpaRepository.updateCategory(
            id = id,
            category = category,
            source = CategorySource.USER,
            changeable = SavedItem.CATEGORY_CHANGEABLE,
            now = now,
        )

    @Transactional
    override fun updateProcessStatus(id: Long, status: ProcessStatus, failCode: ItemFailReason?, now: Instant): Int =
        savedItemJpaRepository.updateProcessStatus(id, status, failCode, now)

    @Transactional
    override fun failProcessing(id: Long, reason: ItemFailReason, now: Instant): Int =
        savedItemJpaRepository.failProcessing(id, reason, Category.ETC, CategorySource.AI, now)

    @Transactional
    override fun replaceKeywords(savedItemId: Long, keywords: List<String>, now: Instant): List<SavedItemKeyword> {
        val replacements = keywords.distinct().mapIndexed { index, keyword ->
            SavedItemKeyword(savedItemId, keyword, index, now)
        }
        keywordJpaRepository.deleteBySavedItemId(savedItemId)
        return keywordJpaRepository.saveAll(replacements.map { it.toEntity() }).map { it.toDomain() }
    }

    override fun findKeywords(savedItemId: Long): List<SavedItemKeyword> =
        keywordJpaRepository.findBySavedItemIdOrderBySortOrder(savedItemId).map { it.toDomain() }

    @Transactional
    override fun saveEmbedding(embedding: SavedItemEmbedding): Boolean {
        val entity = embedding.toEntity()
        return embeddingJpaRepository.upsertIfNewer(
            savedItemId = entity.savedItemId,
            memberId = entity.memberId,
            embedding = entity.embedding,
            dimension = entity.dimension,
            embeddingModel = entity.embeddingModel,
            savedItemVersion = entity.savedItemVersion,
            createdAt = entity.createdAt,
        ) == 1
    }

    override fun findEmbedding(savedItemId: Long): SavedItemEmbedding? =
        embeddingJpaRepository.findById(savedItemId).orElse(null)?.toDomain()

    @Transactional
    override fun deleteEmbeddingUpTo(savedItemId: Long, savedItemVersion: Long): Boolean =
        embeddingJpaRepository.deleteBySavedItemIdUpToVersion(savedItemId, savedItemVersion) == 1

    override fun findEmbeddings(memberId: Long): List<SavedItemEmbedding> =
        embeddingJpaRepository.findSearchable(memberId).map { it.toDomain() }

    /** 개수 셋, 최근 목록, 미확인 저장 시각과 썸네일, 정리 중인 개수를 REPEATABLE READ 한 트랜잭션에서 읽어 같은 스냅샷을 본다. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    override fun findCollectionSummary(
        memberId: Long,
        recentLimit: Int,
        includeUnfinished: Boolean,
    ): ItemCollectionSummary {
        val condition = ItemListCondition(includeUnfinished)
        val thumbnail = collectionJpaRepository
            .findUnconfirmedWithThumbnail(
                memberId,
                ProcessStatus.DONE,
                SavedItem.COLLECTED_WITH_CATEGORY,
                includeUnfinished,
                Limit.of(1),
            )
            .firstOrNull()
            ?.toDomain()
        return ItemCollectionSummary(
            totalCount = countCards(memberId, ItemFilter.ALL, condition),
            unconfirmedCount = countCards(memberId, ItemFilter.UNCONFIRMED, condition),
            bookmarkedCount = countCards(memberId, ItemFilter.BOOKMARKED, condition),
            recent = findCards(memberId, ItemFilter.ALL, after = null, limit = recentLimit, condition),
            unconfirmedLastSavedAt = collectionJpaRepository
                .findUnconfirmedSavedAt(
                    memberId,
                    ProcessStatus.DONE,
                    SavedItem.COLLECTED_WITH_CATEGORY,
                    includeUnfinished,
                    Limit.of(1),
                )
                .firstOrNull(),
            unconfirmedThumbnailUrl = thumbnail?.ogImageUrl,
            unconfirmedThumbnailImageId = thumbnail?.imageId,
            unconfirmedThumbnailKey = thumbnail?.shownThumbnailKey,
            inProgressCount = collectionJpaRepository.countByStatus(memberId, SavedItem.BEING_PROCESSED),
        )
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    override fun findCategoryCounts(memberId: Long, except: Set<Long>): List<ItemCategoryCount> {
        val excluded = except.orNoItem()
        val latest = collectionJpaRepository
            .findLatestWithThumbnailByCategory(memberId, SavedItem.COLLECTED_WITH_CATEGORY.map { it.name }, excluded)
            .map { it.toDomain() }
            .associateBy { it.category }
        return collectionJpaRepository.countByCategory(memberId, SavedItem.COLLECTED_WITH_CATEGORY, excluded)
            .map { ItemCategoryCount(it.category, it.count, latest[it.category]) }
    }

    override fun countByCategorySince(memberId: Long, since: Instant, except: Set<Long>): Map<Category, Long> =
        collectionJpaRepository
            .countByCategorySince(memberId, SavedItem.COLLECTED_WITH_CATEGORY, except.orNoItem(), since)
            .associate { it.category to it.count }

    override fun findRecentWithThumbnail(
        memberId: Long,
        category: Category,
        since: Instant,
        except: Set<Long>,
        limit: Int,
    ): List<SavedItem> = collectionJpaRepository
        .findRecentWithThumbnail(
            memberId,
            SavedItem.COLLECTED_WITH_CATEGORY,
            except.orNoItem(),
            since,
            category,
            Limit.of(limit),
        )
        .map { it.toDomain() }

    override fun findAttentionItems(
        memberId: Long,
        group: AttentionGroup,
        after: ItemCursor?,
        limit: Int,
        batchId: Long?,
    ): List<SavedItem> {
        val entities = if (after == null) {
            attentionJpaRepository.findFirstPage(
                memberId,
                group == AttentionGroup.RETRY,
                SavedItem.ATTENTION_FAIL_REASONS,
                batchId,
                Limit.of(limit),
            )
        } else {
            attentionJpaRepository.findPageAfter(
                memberId,
                group == AttentionGroup.RETRY,
                SavedItem.ATTENTION_FAIL_REASONS,
                batchId,
                after.savedAt,
                after.id,
                Limit.of(limit),
            )
        }
        return entities.map { it.toDomain() }
    }

    /** 두 개수를 REPEATABLE READ 한 트랜잭션에서 세어 같은 스냅샷을 본다. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    override fun countAttention(memberId: Long, batchId: Long?): ItemAttentionCounts = ItemAttentionCounts(
        retry = attentionJpaRepository.count(memberId, failed = true, SavedItem.ATTENTION_FAIL_REASONS, batchId),
        memo = attentionJpaRepository.count(memberId, failed = false, SavedItem.ATTENTION_FAIL_REASONS, batchId),
    )

    override fun findUnfinishedIdsInBatch(memberId: Long, batchId: Long): List<Long> =
        batchJpaRepository.findIdsIn(memberId, batchId, SavedItem.BEING_PROCESSED)

    override fun countFailedInBatch(memberId: Long, batchId: Long): Long =
        batchJpaRepository.count(memberId, batchId, ProcessStatus.FAILED)

    override fun findCards(
        memberId: Long,
        filter: ItemFilter,
        after: ItemCursor?,
        limit: Int,
        condition: ItemListCondition,
        fallenToEtc: Set<Long>,
    ): List<ItemCard> {
        val entities = if (after == null) {
            collectionJpaRepository.findFirstPage(
                memberId = memberId,
                done = ProcessStatus.DONE,
                collected = SavedItem.COLLECTED_WITH_CATEGORY,
                includeUnfinished = condition.includeUnfinished,
                unconfirmedOnly = unconfirmedOnly(filter, condition),
                bookmarkedOnly = filter == ItemFilter.BOOKMARKED,
                confirmedOnly = condition.confirmed == true,
                linksOnly = condition.itemType == ItemType.LINK,
                imagesOnly = condition.itemType == ItemType.IMAGE,
                category = condition.category,
                etcOnly = condition.category == Category.ETC,
                fallenToEtc = fallenToEtc.orNoItem(),
                limit = Limit.of(limit),
            )
        } else {
            collectionJpaRepository.findPageAfter(
                memberId = memberId,
                done = ProcessStatus.DONE,
                collected = SavedItem.COLLECTED_WITH_CATEGORY,
                includeUnfinished = condition.includeUnfinished,
                unconfirmedOnly = unconfirmedOnly(filter, condition),
                bookmarkedOnly = filter == ItemFilter.BOOKMARKED,
                confirmedOnly = condition.confirmed == true,
                linksOnly = condition.itemType == ItemType.LINK,
                imagesOnly = condition.itemType == ItemType.IMAGE,
                category = condition.category,
                etcOnly = condition.category == Category.ETC,
                fallenToEtc = fallenToEtc.orNoItem(),
                afterSavedAt = after.savedAt,
                afterId = after.id,
                limit = Limit.of(limit),
            )
        }
        return entities.map { ItemCard.of(it.toDomain()) }
    }

    override fun countCards(
        memberId: Long,
        filter: ItemFilter,
        condition: ItemListCondition,
        fallenToEtc: Set<Long>,
    ): Long = collectionJpaRepository.count(
        memberId = memberId,
        done = ProcessStatus.DONE,
        collected = SavedItem.COLLECTED_WITH_CATEGORY,
        includeUnfinished = condition.includeUnfinished,
        unconfirmedOnly = unconfirmedOnly(filter, condition),
        bookmarkedOnly = filter == ItemFilter.BOOKMARKED,
        confirmedOnly = condition.confirmed == true,
        linksOnly = condition.itemType == ItemType.LINK,
        imagesOnly = condition.itemType == ItemType.IMAGE,
        category = condition.category,
        etcOnly = condition.category == Category.ETC,
        fallenToEtc = fallenToEtc.orNoItem(),
    )

    @Transactional
    override fun confirm(id: Long, now: Instant): Int = savedItemJpaRepository.updateConfirmed(id, now)

    @Transactional
    override fun bookmark(id: Long, now: Instant): Int = savedItemJpaRepository.updateBookmarked(id, now)

    @Transactional
    override fun unbookmark(id: Long): Int = savedItemJpaRepository.updateUnbookmarked(id)

    @Transactional
    override fun addView(id: Long, now: Instant): Int =
        savedItemJpaRepository.addView(id, now, countedBefore = now.minus(SavedItem.VIEW_COUNT_INTERVAL))

    private fun unconfirmedOnly(filter: ItemFilter, condition: ItemListCondition) =
        filter == ItemFilter.UNCONFIRMED || condition.confirmed == false

    /** 빈 목록은 `not in (null)` 이 되어 모든 행이 빠진다. 저장물 ID 는 1 부터라 0 은 어떤 저장물도 아니다. */
    private fun Set<Long>.orNoItem(): Set<Long> = ifEmpty { setOf(0L) }

    /** 삭제 시각을 채우고, 채웠으면 같은 트랜잭션에서 임베딩 행을 지운다. */
    @Transactional
    override fun delete(id: Long, now: Instant): Int {
        val deleted = savedItemJpaRepository.markDeleted(id, now)
        if (deleted == 1) embeddingJpaRepository.deleteBySavedItemId(id)
        return deleted
    }

    @Transactional
    override fun fallBackToEtc(id: Long, now: Instant): Int = savedItemJpaRepository.updateEtcOnClassifyError(
        id,
        Category.ETC,
        CategorySource.AI,
        CategorySource.USER,
        CollectLevel.LINK_MEMO,
        ProcessStatus.DONE,
        ProcessStatus.FAILED,
        now,
    )

    @Transactional
    override fun updateMemo(id: Long, memo: String?, now: Instant): Int = if (memo == null) {
        savedItemJpaRepository.clearMemo(id, SavedItem.MEMO_EDITABLE, now)
    } else {
        savedItemJpaRepository.updateMemo(id, memo, SavedItem.MEMO_EDITABLE, now)
    }

    override fun findImportItems(
        memberId: Long,
        filter: ImportFilter,
        after: ItemCursor?,
        limit: Int,
    ): List<SavedItem> {
        val unclassifiedOnly = filter == ImportFilter.UNCLASSIFIED
        val entities = if (after == null) {
            importJpaRepository.findFirstPage(
                memberId,
                SavedItem.COLLECTED_WITH_CATEGORY,
                ProcessStatus.DONE,
                unclassifiedOnly,
                Limit.of(limit),
            )
        } else {
            importJpaRepository.findPageAfter(
                memberId,
                SavedItem.COLLECTED_WITH_CATEGORY,
                ProcessStatus.DONE,
                unclassifiedOnly,
                after.savedAt,
                after.id,
                Limit.of(limit),
            )
        }
        return entities.map { it.toDomain() }
    }

    /** 두 개수를 REPEATABLE READ 한 트랜잭션에서 세어 같은 스냅샷을 본다. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    override fun countImportItems(memberId: Long): ImportCounts = ImportCounts(
        all = importJpaRepository.count(
            memberId,
            SavedItem.COLLECTED_WITH_CATEGORY,
            ProcessStatus.DONE,
            unclassifiedOnly = false,
        ),
        unclassified = importJpaRepository.count(
            memberId,
            SavedItem.COLLECTED_WITH_CATEGORY,
            ProcessStatus.DONE,
            unclassifiedOnly = true,
        ),
    )

    override fun findPendingIds(memberId: Long): List<Long> =
        importJpaRepository.findIdsByStatus(memberId, ProcessStatus.PENDING)

    override fun findMineByIds(memberId: Long, ids: Collection<Long>): List<SavedItem> {
        if (ids.isEmpty()) return emptyList()
        return importJpaRepository.findMineByIds(memberId, ids).map { it.toDomain() }
    }

    @Transactional
    override fun resetForRetry(id: Long, now: Instant): Int = savedItemJpaRepository.resetForRetry(id, now)

    @Transactional
    override fun startProcessing(id: Long, now: Instant): Int = savedItemJpaRepository.startProcessing(id, now)

    override fun findProcessingIds(limit: Int): List<Long> = savedItemJpaRepository.findProcessingIds(Limit.of(limit))

    override fun findPendingIdsAfter(afterId: Long, limit: Int): List<Long> =
        savedItemJpaRepository.findPendingIdsAfter(afterId, Limit.of(limit))

    override fun findIdsWithoutFreshEmbeddingAfter(afterId: Long, limit: Int): List<Long> =
        savedItemJpaRepository.findIdsWithoutFreshEmbeddingAfter(afterId, Limit.of(limit))

    @Transactional
    override fun failByDeadline(id: Long, now: Instant): Int =
        savedItemJpaRepository.failByDeadline(id, ItemFailReason.TEMPORARY, Category.ETC, CategorySource.AI, now)

    @Transactional
    override fun insertImage(image: ItemImage) {
        imageJpaRepository.save(image.toEntity())
    }

    override fun findImage(id: UUID): ItemImage? = imageJpaRepository.findById(id).orElse(null)?.toDomain()

    override fun findImages(ids: Set<UUID>): List<ItemImage> = imageJpaRepository.findAllById(ids).map { it.toDomain() }

    override fun findUsedImageIds(imageIds: Set<UUID>): Set<UUID> =
        if (imageIds.isEmpty()) emptySet() else savedItemJpaRepository.findUsedImageIds(imageIds).toSet()

    override fun findActiveImageHashes(memberId: Long, contentHashes: Set<String>): Set<String> =
        if (contentHashes.isEmpty()) {
            emptySet()
        } else {
            savedItemJpaRepository.findActiveImageHashes(memberId, contentHashes).toSet()
        }

    override fun findImageKeys(ids: Collection<UUID>): Map<UUID, ImageKey> {
        if (ids.isEmpty()) return emptyMap()
        return imageJpaRepository.findAllById(ids).associate { it.id to ImageKey(it.imageKey) }
    }

    override fun findByImageId(imageId: UUID): SavedItem? = savedItemJpaRepository.findByImageId(imageId)?.toDomain()

    override fun findActiveByImageHash(memberId: Long, contentHash: String): SavedItem? =
        savedItemJpaRepository.findActiveByImageHash(memberId, contentHash, Limit.of(1)).firstOrNull()?.toDomain()

    override fun countImagesCreatedSince(memberIds: Collection<Long>, since: Instant): Long =
        savedItemJpaRepository.countImagesCreatedSince(memberIds, since)

    override fun findRemovableImages(uploadedBefore: Instant, limit: Int): List<ItemImage> =
        savedItemJpaRepository.findRemovableImages(uploadedBefore, Limit.of(limit)).map { it.toDomain() }

    @Transactional
    override fun deleteImage(id: UUID) {
        imageJpaRepository.deleteRow(id)
    }

    @Transactional
    override fun assignThumbnailKey(id: Long, key: ImageKey): ImageKey? {
        savedItemJpaRepository.updateThumbnailKeyIfAbsent(id, key.value)
        return savedItemJpaRepository.findAliveThumbnailKey(id)?.let(::ImageKey)
    }

    @Transactional
    override fun clearThumbnailKey(id: Long) {
        savedItemJpaRepository.clearThumbnailKey(id)
    }

    @Transactional
    override fun restoreRemovableThumbnailKey(id: Long, key: ImageKey) {
        savedItemJpaRepository.updateDeletedThumbnailKey(id, key.value)
    }

    override fun findRemovableThumbnails(limit: Int): List<ItemThumbnail> =
        savedItemJpaRepository.findDeletedWithThumbnail(Limit.of(limit)).mapNotNull { it.toThumbnail() }

    override fun findThumbnailsOf(memberId: Long): List<ItemThumbnail> =
        savedItemJpaRepository.findByMemberIdAndThumbnailKeyIsNotNull(memberId).mapNotNull { it.toThumbnail() }

    private fun SavedItemJpaEntity.toThumbnail(): ItemThumbnail? =
        thumbnailKey?.let { ItemThumbnail(checkNotNull(id), ImageKey(it)) }

    override fun findImagesOf(memberId: Long): List<ItemImage> =
        imageJpaRepository.findByMemberId(memberId).map { it.toDomain() }

    override fun findIdsIncludingDeleted(memberId: Long): List<Long> =
        savedItemJpaRepository.findIdsIncludingDeleted(memberId)

    @Transactional
    override fun purge(memberId: Long): Int {
        keywordJpaRepository.deleteAllOfMember(memberId)
        embeddingJpaRepository.deleteAllOfMember(memberId)
        return savedItemJpaRepository.deleteAllOfMember(memberId)
    }
}
