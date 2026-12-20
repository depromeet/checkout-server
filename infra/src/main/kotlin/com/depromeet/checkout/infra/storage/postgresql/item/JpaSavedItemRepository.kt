package com.depromeet.checkout.infra.storage.postgresql.item

import com.depromeet.checkout.core.item.AnalysisResult
import com.depromeet.checkout.core.item.Category
import com.depromeet.checkout.core.item.CategorySource
import com.depromeet.checkout.core.item.ImportCounts
import com.depromeet.checkout.core.item.ImportFilter
import com.depromeet.checkout.core.item.ItemCard
import com.depromeet.checkout.core.item.ItemCollectionSummary
import com.depromeet.checkout.core.item.ItemCursor
import com.depromeet.checkout.core.item.ItemFailReason
import com.depromeet.checkout.core.item.ItemFilter
import com.depromeet.checkout.core.item.ProcessStatus
import com.depromeet.checkout.core.item.SavedItem
import com.depromeet.checkout.core.item.SavedItemEmbedding
import com.depromeet.checkout.core.item.SavedItemInsertResult
import com.depromeet.checkout.core.item.SavedItemKeyword
import com.depromeet.checkout.core.item.SavedItemRepository
import org.springframework.data.domain.Limit
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

@Repository
class JpaSavedItemRepository(
    private val savedItemJpaRepository: SavedItemJpaRepository,
    private val keywordJpaRepository: SavedItemKeywordJpaRepository,
    private val embeddingJpaRepository: SavedItemEmbeddingJpaRepository,
    private val collectionJpaRepository: SavedItemCollectionJpaRepository,
    private val importJpaRepository: SavedItemImportJpaRepository,
) : SavedItemRepository {
    /** 새 저장물만 받는다. 분석 결과(카테고리·상세 정보 등)는 [saveAnalysisResult] 로 채운다. */
    @Transactional
    override fun insert(item: SavedItem): SavedItemInsertResult {
        require(item.id == null && item.category == null && item.categoryData == null) { "새 저장물만 삽입한다" }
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
            now = item.createdAt,
        )
        if (insertedId != null) return SavedItemInsertResult.Inserted(insertedId)

        val existingId = checkNotNull(savedItemJpaRepository.findActiveId(item.memberId, item.normalizedUrlHash)) {
            "삽입이 충돌했는데 기존 저장물이 없다. 그 사이 삭제됐다. memberId=${item.memberId}"
        }
        return SavedItemInsertResult.AlreadySaved(existingId)
    }

    override fun findById(id: Long): SavedItem? = savedItemJpaRepository.findById(id).orElse(null)?.toDomain()

    override fun findByIdLocked(id: Long): SavedItem? = savedItemJpaRepository.lockById(id)?.toDomain()

    override fun findActiveByUrlHash(memberId: Long, normalizedUrlHash: String): SavedItem? =
        savedItemJpaRepository.findByMemberIdAndNormalizedUrlHashAndDeletedAtIsNull(
            memberId,
            normalizedUrlHash,
        )?.toDomain()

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
            changeable = CATEGORY_CHANGEABLE,
            now = now,
        )

    @Transactional
    override fun updateProcessStatus(id: Long, status: ProcessStatus, failCode: ItemFailReason?, now: Instant): Int =
        savedItemJpaRepository.updateProcessStatus(id, status, failCode, now)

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

    /** 개수 셋, 최근 목록, 미확인 저장 시각과 썸네일을 REPEATABLE READ 한 트랜잭션에서 읽어 같은 스냅샷을 본다. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    override fun findCollectionSummary(memberId: Long, recentLimit: Int): ItemCollectionSummary = ItemCollectionSummary(
        totalCount = countCards(memberId, ItemFilter.ALL),
        unconfirmedCount = countCards(memberId, ItemFilter.UNCONFIRMED),
        bookmarkedCount = countCards(memberId, ItemFilter.BOOKMARKED),
        recent = findCards(memberId, ItemFilter.ALL, after = null, limit = recentLimit),
        unconfirmedLastSavedAt = collectionJpaRepository
            .findUnconfirmedSavedAt(memberId, ProcessStatus.DONE, ProcessStatus.FAILED, Limit.of(1))
            .firstOrNull(),
        unconfirmedThumbnailUrl = collectionJpaRepository
            .findUnconfirmedThumbnailUrls(memberId, ProcessStatus.DONE, ProcessStatus.FAILED, Limit.of(1))
            .firstOrNull(),
    )

    override fun findCards(memberId: Long, filter: ItemFilter, after: ItemCursor?, limit: Int): List<ItemCard> {
        val entities = if (after == null) {
            collectionJpaRepository.findFirstPage(
                memberId,
                ProcessStatus.DONE,
                ProcessStatus.FAILED,
                filter.unconfirmedOnly(),
                filter.bookmarkedOnly(),
                Limit.of(limit),
            )
        } else {
            collectionJpaRepository.findPageAfter(
                memberId,
                ProcessStatus.DONE,
                ProcessStatus.FAILED,
                filter.unconfirmedOnly(),
                filter.bookmarkedOnly(),
                after.savedAt,
                after.id,
                Limit.of(limit),
            )
        }
        return entities.map { it.toCard() }
    }

    override fun countCards(memberId: Long, filter: ItemFilter): Long = collectionJpaRepository.count(
        memberId,
        ProcessStatus.DONE,
        ProcessStatus.FAILED,
        filter.unconfirmedOnly(),
        filter.bookmarkedOnly(),
    )

    @Transactional
    override fun confirm(id: Long, now: Instant): Int = savedItemJpaRepository.updateConfirmed(id, now)

    @Transactional
    override fun bookmark(id: Long, now: Instant): Int = savedItemJpaRepository.updateBookmarked(id, now)

    @Transactional
    override fun unbookmark(id: Long): Int = savedItemJpaRepository.updateUnbookmarked(id)

    private fun ItemFilter.unconfirmedOnly() = this == ItemFilter.UNCONFIRMED

    private fun ItemFilter.bookmarkedOnly() = this == ItemFilter.BOOKMARKED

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
        ProcessStatus.DONE,
        ProcessStatus.FAILED,
        now,
    )

    @Transactional
    override fun updateMemo(id: Long, memo: String?, now: Instant): Int = if (memo == null) {
        savedItemJpaRepository.clearMemo(id, MEMO_EDITABLE, now)
    } else {
        savedItemJpaRepository.updateMemo(id, memo, MEMO_EDITABLE, now)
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
                COLLECTED,
                ProcessStatus.DONE,
                unclassifiedOnly,
                Limit.of(limit),
            )
        } else {
            importJpaRepository.findPageAfter(
                memberId,
                COLLECTED,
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
        all = importJpaRepository.count(memberId, COLLECTED, ProcessStatus.DONE, unclassifiedOnly = false),
        unclassified = importJpaRepository.count(memberId, COLLECTED, ProcessStatus.DONE, unclassifiedOnly = true),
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

    @Transactional
    override fun failByDeadline(id: Long, now: Instant): Int = savedItemJpaRepository.failByDeadline(id, now)

    companion object {
        /** 카테고리가 있으면 컬렉션에 들어가는 처리 상태(spec `be/api-collection.md` 2절). 가져오기 목록은 이 상태의 카테고리 있는 저장물을 뺀다. */
        private val COLLECTED = listOf(ProcessStatus.DONE, ProcessStatus.FAILED)

        /** 정리 전 · 정리 중에는 메모를 쓸 수 없다(S-6 409). */
        private val MEMO_EDITABLE = listOf(ProcessStatus.DONE, ProcessStatus.FAILED)

        /** 처리가 끝난 저장물만 카테고리를 고칠 수 있다. 처리 중에 고치면 PROCESSING 에 갇힐 수 있다. */
        private val CATEGORY_CHANGEABLE = listOf(ProcessStatus.DONE, ProcessStatus.FAILED)
    }
}
