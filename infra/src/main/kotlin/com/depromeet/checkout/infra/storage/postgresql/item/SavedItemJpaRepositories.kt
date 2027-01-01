package com.depromeet.checkout.infra.storage.postgresql.item

import com.depromeet.checkout.core.item.Category
import com.depromeet.checkout.core.item.CategorySource
import com.depromeet.checkout.core.item.ItemFailReason
import com.depromeet.checkout.core.item.ProcessStatus
import com.depromeet.checkout.core.link.CollectLevel
import com.depromeet.checkout.core.link.Platform
import jakarta.persistence.LockModeType
import org.springframework.data.domain.Limit
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.Repository
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

interface SavedItemJpaRepository : JpaRepository<SavedItemJpaEntity, Long> {
    @Query("select e.id from SavedItemJpaEntity e where e.memberId = :memberId")
    fun findIdsIncludingDeleted(@Param("memberId") memberId: Long): List<Long>

    /** 회원의 모든 저장물 행을 지운 것까지 없앤다. 탈퇴한 회원의 데이터를 지울 때만 쓴다. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from SavedItemJpaEntity e where e.memberId = :memberId")
    fun deleteAllOfMember(@Param("memberId") memberId: Long): Int

    @Query("select count(e) > 0 from SavedItemJpaEntity e where e.memberId = :memberId and e.deletedAt is null")
    fun existsAlive(@Param("memberId") memberId: Long): Boolean

    @Query(
        """
        select count(e) > 0 from SavedItemJpaEntity e
        where e.memberId = :memberId and e.deletedAt is null and e.processStatus in :statuses
        """,
    )
    fun existsAliveIn(
        @Param("memberId") memberId: Long,
        @Param("statuses") statuses: Collection<ProcessStatus>,
    ): Boolean

    /** 저장물 행을 `for update` 로 잠근다. 호출한 쪽의 트랜잭션이 끝날 때까지 이 행을 바꾸는 요청은 기다린다. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from SavedItemJpaEntity s where s.id = :id")
    fun lockById(@Param("id") id: Long): SavedItemJpaEntity?

    /**
     * 삭제되지 않은 같은 링크가 없을 때만 삽입하고 새 ID 를 돌려준다. 있으면 null.
     * ON CONFLICT 에는 부분 유일 인덱스의 WHERE 조건까지 적어야 그 인덱스를 고른다.
     */
    @Query(
        value = """
            insert into saved_item (
                member_id, original_url, normalized_url, normalized_url_hash, platform, collect_level, memo,
                memo_written_at, title, og_image_url, video_start_seconds, process_status, category, category_source,
                version, created_at, updated_at, image_id, save_route, import_source,
                import_batch_id
            ) values (
                :memberId, :originalUrl, :normalizedUrl, :normalizedUrlHash, :platform, :collectLevel, :memo,
                :memoWrittenAt, :title, :ogImageUrl, :videoStartSeconds, :processStatus, :category, :categorySource,
                0, :now, :now, :imageId, :saveRoute, :importSource, cast(:importBatchId as bigint)
            )
            on conflict (member_id, normalized_url_hash) where deleted_at is null do nothing
            returning id
        """,
        nativeQuery = true,
    )
    fun insertIfAbsent(
        @Param("memberId") memberId: Long,
        @Param("originalUrl") originalUrl: String?,
        @Param("normalizedUrl") normalizedUrl: String?,
        @Param("normalizedUrlHash") normalizedUrlHash: String?,
        @Param("platform") platform: String,
        @Param("collectLevel") collectLevel: String,
        @Param("memo") memo: String?,
        @Param("memoWrittenAt") memoWrittenAt: Instant?,
        @Param("title") title: String?,
        @Param("ogImageUrl") ogImageUrl: String?,
        @Param("videoStartSeconds") videoStartSeconds: Int?,
        @Param("processStatus") processStatus: String,
        @Param("category") category: String?,
        @Param("categorySource") categorySource: String?,
        @Param("now") now: Instant,
        @Param("imageId") imageId: UUID?,
        @Param("saveRoute") saveRoute: String,
        @Param("importSource") importSource: String?,
        @Param("importBatchId") importBatchId: Long?,
    ): Long?

    @Query(
        """
        select e.id from SavedItemJpaEntity e
        where e.memberId = :memberId and e.normalizedUrlHash = :hash and e.deletedAt is null
        """,
    )
    fun findActiveId(@Param("memberId") memberId: Long, @Param("hash") normalizedUrlHash: String): Long?

    @Query(
        """
        select e.normalizedUrlHash from SavedItemJpaEntity e
        where e.memberId = :memberId and e.normalizedUrlHash in :hashes and e.deletedAt is null
        """,
    )
    fun findActiveUrlHashes(
        @Param("memberId") memberId: Long,
        @Param("hashes") normalizedUrlHashes: Collection<String>,
    ): List<String>

    fun findByMemberIdAndNormalizedUrlHashAndDeletedAtIsNull(
        memberId: Long,
        normalizedUrlHash: String,
    ): SavedItemJpaEntity?

    /** 링크 저장물만, 지운 것도 센다. `idx_saved_item_member_created_all` 을 쓴다. */
    @Query(
        """
        select count(e) from SavedItemJpaEntity e
        where e.memberId in :memberIds and e.createdAt >= :since and e.imageId is null
        """,
    )
    fun countCreatedSince(@Param("memberIds") memberIds: Collection<Long>, @Param("since") since: Instant): Long

    /** 이미지 저장물만, 지운 것도 센다. `idx_saved_item_member_created_all` 을 쓴다. */
    @Query(
        """
        select count(e) from SavedItemJpaEntity e
        where e.memberId in :memberIds and e.createdAt >= :since and e.imageId is not null
        """,
    )
    fun countImagesCreatedSince(@Param("memberIds") memberIds: Collection<Long>, @Param("since") since: Instant): Long

    fun findByImageId(imageId: UUID): SavedItemJpaEntity?

    @Query("select e.imageId from SavedItemJpaEntity e where e.imageId in :imageIds")
    fun findUsedImageIds(@Param("imageIds") imageIds: Collection<UUID>): List<UUID>

    @Query(
        """
        select i.contentHash from SavedItemJpaEntity e join ItemImageJpaEntity i on i.id = e.imageId
        where i.memberId = :memberId and i.contentHash in :hashes and e.memberId = :memberId and e.deletedAt is null
        """,
    )
    fun findActiveImageHashes(
        @Param("memberId") memberId: Long,
        @Param("hashes") contentHashes: Collection<String>,
    ): List<String>

    /** 회원이 담은 같은 이미지. 먼저 담은 것부터. */
    @Query(
        """
        select e from SavedItemJpaEntity e join ItemImageJpaEntity i on i.id = e.imageId
        where i.memberId = :memberId and i.contentHash = :hash and e.memberId = :memberId and e.deletedAt is null
        order by e.id
        """,
    )
    fun findActiveByImageHash(
        @Param("memberId") memberId: Long,
        @Param("hash") contentHash: String,
        limit: Limit,
    ): List<SavedItemJpaEntity>

    /** 지운 저장물의 이미지와, [uploadedBefore] 전에 업로드만 하고 저장하지 않은 이미지. */
    @Query(
        """
        select i from ItemImageJpaEntity i left join SavedItemJpaEntity e on e.imageId = i.id
        where e.deletedAt is not null or (e.id is null and i.createdAt < :uploadedBefore)
        order by i.createdAt, i.id
        """,
    )
    fun findRemovableImages(@Param("uploadedBefore") uploadedBefore: Instant, limit: Limit): List<ItemImageJpaEntity>

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        """
        update SavedItemJpaEntity e set
            e.title = :title, e.ogImageUrl = :ogImageUrl, e.platform = :platform, e.collectLevel = :collectLevel,
            e.category = :category, e.categorySource = :categorySource, e.summary = :summary,
            e.categoryData = :categoryData, e.promptVersion = :promptVersion,
            e.version = e.version + 1, e.updatedAt = :now
        where e.id = :id and e.version = :expectedVersion and e.deletedAt is null
        """,
    )
    fun updateAnalysisResult(
        @Param("id") id: Long,
        @Param("expectedVersion") expectedVersion: Long,
        @Param("title") title: String?,
        @Param("ogImageUrl") ogImageUrl: String?,
        @Param("platform") platform: Platform,
        @Param("collectLevel") collectLevel: CollectLevel,
        @Param("category") category: Category?,
        @Param("categorySource") categorySource: CategorySource?,
        @Param("summary") summary: String?,
        @Param("categoryData") categoryData: Map<String, String>?,
        @Param("promptVersion") promptVersion: String?,
        @Param("now") now: Instant,
    ): Int

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        """
        update SavedItemJpaEntity e set
            e.categoryData = case when e.category = :category then e.categoryData else null end,
            e.category = :category, e.categorySource = :source,
            e.version = e.version + 1, e.updatedAt = :now
        where e.id = :id and e.deletedAt is null and e.processStatus in :changeable
        """,
    )
    fun updateCategory(
        @Param("id") id: Long,
        @Param("category") category: Category,
        @Param("source") source: CategorySource,
        @Param("changeable") changeable: Collection<ProcessStatus>,
        @Param("now") now: Instant,
    ): Int

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        """
        update SavedItemJpaEntity e set e.processStatus = :status, e.failCode = :failCode, e.updatedAt = :now
        where e.id = :id and e.deletedAt is null
        """,
    )
    fun updateProcessStatus(
        @Param("id") id: Long,
        @Param("status") status: ProcessStatus,
        @Param("failCode") failCode: ItemFailReason?,
        @Param("now") now: Instant,
    ): Int

    // 썸네일 파일 이름은 그 컬럼만 바꾼다. version 을 올리면 같은 작업이 이어서 하는 결과 저장이 어긋난다.

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        """
        update SavedItemJpaEntity e set e.thumbnailKey = :key
        where e.id = :id and e.deletedAt is null and e.thumbnailKey is null
        """,
    )
    fun updateThumbnailKeyIfAbsent(@Param("id") id: Long, @Param("key") key: String): Int

    @Query("select e.thumbnailKey from SavedItemJpaEntity e where e.id = :id and e.deletedAt is null")
    fun findAliveThumbnailKey(@Param("id") id: Long): String?

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update SavedItemJpaEntity e set e.thumbnailKey = null where e.id = :id")
    fun clearThumbnailKey(@Param("id") id: Long): Int

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update SavedItemJpaEntity e set e.thumbnailKey = :key where e.id = :id and e.deletedAt is not null")
    fun updateDeletedThumbnailKey(@Param("id") id: Long, @Param("key") key: String): Int

    @Query(
        "select e from SavedItemJpaEntity e where e.deletedAt is not null and e.thumbnailKey is not null order by e.id",
    )
    fun findDeletedWithThumbnail(limit: Limit): List<SavedItemJpaEntity>

    fun findByMemberIdAndThumbnailKeyIsNotNull(memberId: Long): List<SavedItemJpaEntity>

    /** 삭제 시각만 채운다. version · 수정 시각은 그대로 둔다. 이미 지운 행은 바꾸지 않는다. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update SavedItemJpaEntity e set e.deletedAt = :now where e.id = :id and e.deletedAt is null")
    fun markDeleted(@Param("id") id: Long, @Param("now") now: Instant): Int

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        """
        update SavedItemJpaEntity e set e.confirmedAt = :now
        where e.id = :id and e.deletedAt is null and e.confirmedAt is null
        """,
    )
    fun updateConfirmed(@Param("id") id: Long, @Param("now") now: Instant): Int

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        """
        update SavedItemJpaEntity e set e.bookmarkedAt = :now
        where e.id = :id and e.deletedAt is null and e.bookmarkedAt is null
        """,
    )
    fun updateBookmarked(@Param("id") id: Long, @Param("now") now: Instant): Int

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        """
        update SavedItemJpaEntity e set e.bookmarkedAt = null
        where e.id = :id and e.deletedAt is null and e.bookmarkedAt is not null
        """,
    )
    fun updateUnbookmarked(@Param("id") id: Long): Int

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        """
        update SavedItemJpaEntity e set e.viewCount = e.viewCount + 1, e.lastViewedAt = :now
        where e.id = :id and e.deletedAt is null and (e.lastViewedAt is null or e.lastViewedAt < :countedBefore)
        """,
    )
    fun addView(@Param("id") id: Long, @Param("now") now: Instant, @Param("countedBefore") countedBefore: Instant): Int

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        """
        update SavedItemJpaEntity e
        set e.category = :etc, e.categorySource = :ai, e.categoryData = null, e.version = e.version + 1, e.updatedAt = :now
        where e.id = :id and e.deletedAt is null
          and ((e.processStatus = :done and (e.category is null or (e.category = :etc and e.categorySource = :ai)
              or (e.collectLevel = :linkMemo and e.categorySource <> :user)))
            or (e.processStatus = :failed and (e.categorySource is null or e.categorySource <> :user)))
        """,
    )
    fun updateEtcOnClassifyError(
        @Param("id") id: Long,
        @Param("etc") etc: Category,
        @Param("ai") ai: CategorySource,
        @Param("user") user: CategorySource,
        @Param("linkMemo") linkMemo: CollectLevel,
        @Param("done") done: ProcessStatus,
        @Param("failed") failed: ProcessStatus,
        @Param("now") now: Instant,
    ): Int

    // 지금 메모와 다를 때만 바꾼다. SQL 에서 `<> null` 은 참이 되지 않아 지우기(null)는 clearMemo 로 따로 둔다.
    // 쓰거나 고치면 메모 시각을 채우고, 지우기는 메모 시각을 그대로 둔다(메모를 지운 것은 고친 것으로 보지 않는다).
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        """
        update SavedItemJpaEntity e
        set e.memo = :memo, e.memoWrittenAt = :now, e.version = e.version + 1, e.updatedAt = :now
        where e.id = :id and e.deletedAt is null and e.processStatus in :editable
            and (e.memo is null or e.memo <> :memo)
        """,
    )
    fun updateMemo(
        @Param("id") id: Long,
        @Param("memo") memo: String,
        @Param("editable") editable: Collection<ProcessStatus>,
        @Param("now") now: Instant,
    ): Int

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        """
        update SavedItemJpaEntity e set e.memo = null, e.version = e.version + 1, e.updatedAt = :now
        where e.id = :id and e.deletedAt is null and e.processStatus in :editable and e.memo is not null
        """,
    )
    fun clearMemo(
        @Param("id") id: Long,
        @Param("editable") editable: Collection<ProcessStatus>,
        @Param("now") now: Instant,
    ): Int

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        """
        update SavedItemJpaEntity e set e.processStatus = 'PENDING', e.failCode = null, e.updatedAt = :now
        where e.id = :id and e.processStatus = 'FAILED' and e.deletedAt is null
        """,
    )
    fun resetForRetry(@Param("id") id: Long, @Param("now") now: Instant): Int

    /** 정리 전 저장물만 정리 중으로. 정리 5분 마감으로 정리 실패가 된 저장물은 바꾸지 않는다. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        """
        update SavedItemJpaEntity e set e.processStatus = 'PROCESSING', e.failCode = null, e.updatedAt = :now
        where e.id = :id and e.processStatus = 'PENDING' and e.deletedAt is null
        """,
    )
    fun startProcessing(@Param("id") id: Long, @Param("now") now: Instant): Int

    /** 지우지 않은 정리 중 저장물의 ID. 정리 중인 행은 적어 인덱스를 두지 않았다. */
    @Query(
        """
        select e.id from SavedItemJpaEntity e
        where e.processStatus = 'PROCESSING' and e.deletedAt is null
        order by e.id
        """,
    )
    fun findProcessingIds(limit: Limit): List<Long>

    /** 지우지 않은 정리 전 저장물의 ID. 정리 전인 행은 적어 인덱스를 두지 않았다. */
    @Query(
        """
        select e.id from SavedItemJpaEntity e
        where e.id > :afterId and e.processStatus = 'PENDING' and e.deletedAt is null
        order by e.id
        """,
    )
    fun findPendingIdsAfter(@Param("afterId") afterId: Long, limit: Limit): List<Long>

    /** 벡터가 없거나 낡은 정리 완료 저장물의 ID. PK 순서로 모두 훑으므로 자주 부르지 않는다. */
    @Query(
        """
        select e.id from SavedItemJpaEntity e left join SavedItemEmbeddingJpaEntity v on v.savedItemId = e.id
        where e.id > :afterId and e.processStatus = 'DONE' and e.deletedAt is null
          and (v.savedItemVersion < e.version
            or (v.savedItemId is null and (trim(e.summary) <> '' or trim(e.memo) <> '')))
        order by e.id
        """,
    )
    fun findIdsWithoutFreshEmbeddingAfter(@Param("afterId") afterId: Long, limit: Limit): List<Long>

    /** 정리 실패로 끝낸다. 카테고리는 [FAIL_PROCESSING] 을 따른다. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("$FAIL_PROCESSING where e.id = :id and e.deletedAt is null")
    fun failProcessing(
        @Param("id") id: Long,
        @Param("reason") reason: ItemFailReason,
        @Param("etc") etc: Category,
        @Param("ai") ai: CategorySource,
        @Param("now") now: Instant,
    ): Int

    /** 정리 5분 마감. 정리 완료가 아니고 지우지 않은 저장물만. 카테고리는 [FAIL_PROCESSING] 을 따른다. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("$FAIL_PROCESSING where e.id = :id and e.processStatus <> 'DONE' and e.deletedAt is null")
    fun failByDeadline(
        @Param("id") id: Long,
        @Param("reason") reason: ItemFailReason,
        @Param("etc") etc: Category,
        @Param("ai") ai: CategorySource,
        @Param("now") now: Instant,
    ): Int
}

/**
 * 정리 실패로 바꾸고, 카테고리가 없으면 AI 가 고른 기타로 두고 version 을 올린다. 카테고리가 있으면 카테고리 · version 은 그대로다.
 * 한 UPDATE 라 카테고리가 없는 정리 실패가 화면에 보이는 순간이 없다. 파라미터는 reason, etc, ai, now 다.
 */
private const val FAIL_PROCESSING =
    "update SavedItemJpaEntity e set e.processStatus = 'FAILED', e.failCode = :reason, " +
        "e.version = case when e.category is null then e.version + 1 else e.version end, " +
        "e.category = coalesce(e.category, :etc), e.categorySource = coalesce(e.categorySource, :ai), e.updatedAt = :now"

/**
 * 컬렉션에 들어가는([com.depromeet.checkout.core.item.SavedItem.isInCollection]) 지우지 않은 회원의 저장물.
 * 파라미터는 memberId, done, collected, includeUnfinished 다. `or` 가 있어 바깥 괄호까지 상수에 둔다.
 */
private const val IN_COLLECTION =
    "e.memberId = :memberId and e.deletedAt is null " +
        "and (:includeUnfinished = true or e.processStatus = :done " +
        "or (e.processStatus in :collected and e.category is not null))"

/**
 * 목록(S-2)에서 고른 필터와 조건([com.depromeet.checkout.core.item.ItemListCondition])을 모두 만족하는 저장물. 고르지 않은 조건은 거르지 않는다.
 * 카테고리는 현황의 카테고리별 개수(countByCategory)와 같은 기준이다. 정리가 끝났거나 실패한 것(collected)만 보고,
 * 기타로 볼 저장물(fallenToEtc)은 저장된 카테고리 대신 기타로 본다. etcOnly 는 고른 카테고리가 기타인지다.
 */
private const val MATCHES_CONDITION =
    "(:unconfirmedOnly = false or e.confirmedAt is null) " +
        "and (:confirmedOnly = false or e.confirmedAt is not null) " +
        "and (:bookmarkedOnly = false or e.bookmarkedAt is not null) " +
        "and (:linksOnly = false or e.imageId is null) " +
        "and (:imagesOnly = false or e.imageId is not null) " +
        "and (:category is null or (e.processStatus in :collected " +
        "and ((e.category = :category and e.id not in :fallenToEtc) " +
        "or (:etcOnly = true and e.id in :fallenToEtc))))"

/**
 * 가져오기 전체 목록에 들어가는([com.depromeet.checkout.core.item.SavedItem.isInImportList]) 지우지 않은 회원의 저장물.
 * 파라미터는 memberId, collected 다. 옛 앱이 카테고리 없이 정리를 끝낸 저장물은 컬렉션과 이 목록에 모두 들어가므로 [IN_COLLECTION] 의 반대가 아니다.
 */
private const val IN_IMPORT_LIST =
    "e.memberId = :memberId and e.deletedAt is null and (e.category is null or e.processStatus not in :collected)"

/** 카테고리별로 세는 지우지 않은 회원의 저장물. 파라미터는 memberId, collected, excluded 다. */
private const val IN_CATEGORY =
    "e.memberId = :memberId and e.deletedAt is null " +
        "and e.category is not null and e.processStatus in :collected and e.id not in :excluded"

/** 썸네일이 있는([com.depromeet.checkout.core.item.SavedItem.hasThumbnail]) 저장물. */
private const val HAS_THUMBNAIL =
    "(e.imageId is not null or (e.thumbnailKey is not null and e.title is not null) " +
        "or (e.ogImageUrl is not null and trim(e.ogImageUrl) <> ''))"

/** 한 번에 담은 것으로 좁힌다. null 이면 좁히지 않는다. */
private const val IN_BATCH = "(:batchId is null or e.importBatchId = :batchId)"

/**
 * 확인이 필요한 정보인([com.depromeet.checkout.core.item.SavedItem.attentionGroup]) 지우지 않은 회원의 저장물.
 * failed 가 참이면 정리하지 못한 묶음(RETRY)이고 failReasons 는 그 묶음에 드는 실패 원인이다. 원인이 없는 정리 실패는 일시적 오류로 본다.
 * 거짓이면 메모가 필요한 묶음(MEMO, 정리가 끝난 LINK_MEMO)이다.
 */
private const val NEEDS_ATTENTION =
    "e.memberId = :memberId and e.deletedAt is null and e.memo is null " +
        "and (e.categorySource is null or e.categorySource <> 'USER') " +
        "and ((:failed = true and e.processStatus = 'FAILED' and (e.failCode is null or e.failCode in :failReasons)) " +
        "or (:failed = false and e.processStatus = 'DONE' and e.collectLevel = 'LINK_MEMO'))"

/** 저장한 시각, ID 내림차순에서 커서(afterSavedAt, afterId) 뒤의 저장물. */
private const val AFTER_CURSOR =
    "(e.createdAt < :afterSavedAt or (e.createdAt = :afterSavedAt and e.id < :afterId))"

/**
 * 컬렉션 조회(S-1 · S-2). 컬렉션에 들어가는([com.depromeet.checkout.core.item.SavedItem.isInCollection]) 지우지 않은 회원의 저장물만 본다.
 * 정리가 끝났거나([done]) 카테고리가 있으면 컬렉션에 들어가는 처리 상태([collected])이고 카테고리가 있는 것이다.
 * [includeUnfinished] 면 정리가 끝나지 않은 것까지 모두다.
 * 목록과 개수는 고른 필터와 조건([MATCHES_CONDITION])도 만족하는 것만 본다.
 * 순서는 저장한 시각, ID 내림차순이다. 인덱스 idx_saved_item_member_created 를 탄다.
 */
interface SavedItemCollectionJpaRepository : Repository<SavedItemJpaEntity, Long> {
    @Query(
        """
        select e from SavedItemJpaEntity e
        where $IN_COLLECTION
          and $MATCHES_CONDITION
        order by e.createdAt desc, e.id desc
        """,
    )
    fun findFirstPage(
        @Param("memberId") memberId: Long,
        @Param("done") done: ProcessStatus,
        @Param("collected") collected: Collection<ProcessStatus>,
        @Param("includeUnfinished") includeUnfinished: Boolean,
        @Param("unconfirmedOnly") unconfirmedOnly: Boolean,
        @Param("bookmarkedOnly") bookmarkedOnly: Boolean,
        @Param("confirmedOnly") confirmedOnly: Boolean,
        @Param("linksOnly") linksOnly: Boolean,
        @Param("imagesOnly") imagesOnly: Boolean,
        @Param("category") category: Category?,
        @Param("etcOnly") etcOnly: Boolean,
        @Param("fallenToEtc") fallenToEtc: Collection<Long>,
        limit: Limit,
    ): List<SavedItemJpaEntity>

    @Query(
        """
        select e from SavedItemJpaEntity e
        where $IN_COLLECTION
          and $MATCHES_CONDITION
          and $AFTER_CURSOR
        order by e.createdAt desc, e.id desc
        """,
    )
    fun findPageAfter(
        @Param("memberId") memberId: Long,
        @Param("done") done: ProcessStatus,
        @Param("collected") collected: Collection<ProcessStatus>,
        @Param("includeUnfinished") includeUnfinished: Boolean,
        @Param("unconfirmedOnly") unconfirmedOnly: Boolean,
        @Param("bookmarkedOnly") bookmarkedOnly: Boolean,
        @Param("confirmedOnly") confirmedOnly: Boolean,
        @Param("linksOnly") linksOnly: Boolean,
        @Param("imagesOnly") imagesOnly: Boolean,
        @Param("category") category: Category?,
        @Param("etcOnly") etcOnly: Boolean,
        @Param("fallenToEtc") fallenToEtc: Collection<Long>,
        @Param("afterSavedAt") afterSavedAt: Instant,
        @Param("afterId") afterId: Long,
        limit: Limit,
    ): List<SavedItemJpaEntity>

    @Query(
        """
        select count(e) from SavedItemJpaEntity e
        where $IN_COLLECTION
          and $MATCHES_CONDITION
        """,
    )
    fun count(
        @Param("memberId") memberId: Long,
        @Param("done") done: ProcessStatus,
        @Param("collected") collected: Collection<ProcessStatus>,
        @Param("includeUnfinished") includeUnfinished: Boolean,
        @Param("unconfirmedOnly") unconfirmedOnly: Boolean,
        @Param("bookmarkedOnly") bookmarkedOnly: Boolean,
        @Param("confirmedOnly") confirmedOnly: Boolean,
        @Param("linksOnly") linksOnly: Boolean,
        @Param("imagesOnly") imagesOnly: Boolean,
        @Param("category") category: Category?,
        @Param("etcOnly") etcOnly: Boolean,
        @Param("fallenToEtc") fallenToEtc: Collection<Long>,
    ): Long

    /** 미확인 저장물의 저장 시각, 최근 것부터. 현황(S-1)은 첫 값만 쓴다. */
    @Query(
        """
        select e.createdAt from SavedItemJpaEntity e
        where $IN_COLLECTION
          and e.confirmedAt is null
        order by e.createdAt desc, e.id desc
        """,
    )
    fun findUnconfirmedSavedAt(
        @Param("memberId") memberId: Long,
        @Param("done") done: ProcessStatus,
        @Param("collected") collected: Collection<ProcessStatus>,
        @Param("includeUnfinished") includeUnfinished: Boolean,
        limit: Limit,
    ): List<Instant>

    /**
     * 썸네일이 있는 미확인 저장물, 최근 것부터. 이미지이거나, 글로 정리했고 복사해 둔 썸네일이 있거나(`SavedItem.shownThumbnailKey`),
     * 썸네일 주소가 있는(빈 문자열 · 스페이스뿐인 문자열 제외) 것이다. 현황(S-1)은 첫 값만 쓴다.
     * 최근순으로 읽다가 조건에 맞는 첫 행에서 멈춘다.
     */
    @Query(
        """
        select e from SavedItemJpaEntity e
        where $IN_COLLECTION
          and e.confirmedAt is null
          and $HAS_THUMBNAIL
        order by e.createdAt desc, e.id desc
        """,
    )
    fun findUnconfirmedWithThumbnail(
        @Param("memberId") memberId: Long,
        @Param("done") done: ProcessStatus,
        @Param("collected") collected: Collection<ProcessStatus>,
        @Param("includeUnfinished") includeUnfinished: Boolean,
        limit: Limit,
    ): List<SavedItemJpaEntity>

    @Query(
        """
        select count(e) from SavedItemJpaEntity e
        where e.memberId = :memberId and e.deletedAt is null and e.processStatus in :statuses
        """,
    )
    fun countByStatus(@Param("memberId") memberId: Long, @Param("statuses") statuses: Collection<ProcessStatus>): Long

    /** 카테고리별 저장물 수. 카테고리가 있으면 컬렉션에 들어가는 처리 상태([collected])만 세고 [excluded] 는 뺀다. */
    @Query(
        """
        select e.category as category, count(e) as count from SavedItemJpaEntity e
        where $IN_CATEGORY
        group by e.category
        """,
    )
    fun countByCategory(
        @Param("memberId") memberId: Long,
        @Param("collected") collected: Collection<ProcessStatus>,
        @Param("excluded") excluded: Collection<Long>,
    ): List<CategoryCount>

    /** [countByCategory] 에 저장한 시각이 [since] 이후(같은 시각 포함)인 조건을 더한 것. */
    @Query(
        """
        select e.category as category, count(e) as count from SavedItemJpaEntity e
        where $IN_CATEGORY and e.createdAt >= :since
        group by e.category
        """,
    )
    fun countByCategorySince(
        @Param("memberId") memberId: Long,
        @Param("collected") collected: Collection<ProcessStatus>,
        @Param("excluded") excluded: Collection<Long>,
        @Param("since") since: Instant,
    ): List<CategoryCount>

    /** [countByCategorySince] 가 [category] 로 센 저장물 중 썸네일이 있는 것, 최근 것부터. */
    @Query(
        """
        select e from SavedItemJpaEntity e
        where $IN_CATEGORY and e.createdAt >= :since
          and e.category = :category and $HAS_THUMBNAIL
        order by e.createdAt desc, e.id desc
        """,
    )
    fun findRecentWithThumbnail(
        @Param("memberId") memberId: Long,
        @Param("collected") collected: Collection<ProcessStatus>,
        @Param("excluded") excluded: Collection<Long>,
        @Param("since") since: Instant,
        @Param("category") category: Category,
        limit: Limit,
    ): List<SavedItemJpaEntity>

    /** 카테고리마다 썸네일이 있는 가장 최근 저장물. 조건은 [countByCategory] 에 [findUnconfirmedWithThumbnail] 의 썸네일 조건을 더한 것이다. */
    @Query(
        value = """
            select distinct on (e.category) e.* from saved_item e
            where e.member_id = :memberId and e.deleted_at is null
              and e.category is not null and e.process_status in (:collected) and e.id not in (:excluded)
              and (e.image_id is not null
                or (e.thumbnail_key is not null and e.title is not null)
                or trim(e.og_image_url) <> '')
            order by e.category, e.created_at desc, e.id desc
        """,
        nativeQuery = true,
    )
    fun findLatestWithThumbnailByCategory(
        @Param("memberId") memberId: Long,
        @Param("collected") collected: Collection<String>,
        @Param("excluded") excluded: Collection<Long>,
    ): List<SavedItemJpaEntity>
}

/** 카테고리별 저장물 수(조회 결과 모양). */
interface CategoryCount {
    val category: Category
    val count: Long
}

interface SavedItemKeywordJpaRepository : JpaRepository<SavedItemKeywordJpaEntity, Long> {
    fun findBySavedItemIdOrderBySortOrder(savedItemId: Long): List<SavedItemKeywordJpaEntity>

    /** 바로 DELETE 를 실행한다. 이어서 삽입해도 Hibernate 의 INSERT 우선 순서에 걸리지 않는다. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from SavedItemKeywordJpaEntity k where k.savedItemId = :savedItemId")
    fun deleteBySavedItemId(@Param("savedItemId") savedItemId: Long): Int

    /** 회원의 모든 저장물(지운 것 포함)의 키워드를 지운다. 저장물 행으로 찾으므로 저장물보다 먼저 지운다. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        """
        delete from SavedItemKeywordJpaEntity k
        where k.savedItemId in (select s.id from SavedItemJpaEntity s where s.memberId = :memberId)
        """,
    )
    fun deleteAllOfMember(@Param("memberId") memberId: Long): Int
}

interface SavedItemEmbeddingJpaRepository : JpaRepository<SavedItemEmbeddingJpaEntity, Long> {
    /**
     * 같은 저장물의 행이 없으면 삽입하고, 있으면 [savedItemVersion] 이 더 클 때만 덮어쓴다. 바뀐 행 수(0 또는 1)를 돌려준다.
     * 늦게 끝난 옛 버전 작업이 새 벡터를 덮지 않게 한다.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        value = """
            insert into saved_item_embedding (
                saved_item_id, member_id, embedding, dimension, embedding_model, saved_item_version, created_at
            ) values (
                :savedItemId, :memberId, :embedding, :dimension, :embeddingModel, :savedItemVersion, :createdAt
            )
            on conflict (saved_item_id) do update set
                member_id = excluded.member_id, embedding = excluded.embedding, dimension = excluded.dimension,
                embedding_model = excluded.embedding_model, saved_item_version = excluded.saved_item_version,
                created_at = excluded.created_at
            where saved_item_embedding.saved_item_version < excluded.saved_item_version
        """,
        nativeQuery = true,
    )
    fun upsertIfNewer(
        @Param("savedItemId") savedItemId: Long,
        @Param("memberId") memberId: Long,
        @Param("embedding") embedding: ByteArray,
        @Param("dimension") dimension: Int,
        @Param("embeddingModel") embeddingModel: String,
        @Param("savedItemVersion") savedItemVersion: Long,
        @Param("createdAt") createdAt: Instant,
    ): Int

    /** 채팅 검색 대상. 회원이 같고 지우지 않은 저장물의 임베딩만. 저장물 행의 회원도 다시 확인한다. */
    @Query(
        """
        select e from SavedItemEmbeddingJpaEntity e
        where e.memberId = :memberId
          and exists (
            select 1 from SavedItemJpaEntity s
            where s.id = e.savedItemId and s.memberId = :memberId and s.deletedAt is null
          )
        """,
    )
    fun findSearchable(@Param("memberId") memberId: Long): List<SavedItemEmbeddingJpaEntity>

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from SavedItemEmbeddingJpaEntity e where e.savedItemId = :savedItemId")
    fun deleteBySavedItemId(@Param("savedItemId") savedItemId: Long): Int

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from SavedItemEmbeddingJpaEntity e where e.memberId = :memberId")
    fun deleteAllOfMember(@Param("memberId") memberId: Long): Int

    /** 늦게 끝난 옛 버전 작업이 새 벡터를 지우지 않도록 버전 조건을 건다. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        """
        delete from SavedItemEmbeddingJpaEntity e
        where e.savedItemId = :savedItemId and e.savedItemVersion <= :savedItemVersion
        """,
    )
    fun deleteBySavedItemIdUpToVersion(
        @Param("savedItemId") savedItemId: Long,
        @Param("savedItemVersion") savedItemVersion: Long,
    ): Int
}

/**
 * 가져오기 조회(I-2 · I-5)와 정리 전 저장물 찾기(다시 동의 이어 가기). 지우지 않은 회원의 저장물만 본다.
 * 전체 목록은 카테고리가 생겨 컬렉션에 들어간 것(정리가 끝났거나 정리 실패, [collected])을 뺀다. [unclassifiedOnly] 는 정리가 끝났고 카테고리가 없는 것만 남긴다.
 * 순서는 저장한 시각, ID 내림차순이다. 인덱스 idx_saved_item_member_created 를 탄다.
 */
interface SavedItemImportJpaRepository : Repository<SavedItemJpaEntity, Long> {
    @Query(
        """
        select e from SavedItemJpaEntity e
        where $IN_IMPORT_LIST
          and (:unclassifiedOnly = false or (e.processStatus = :done and e.category is null))
        order by e.createdAt desc, e.id desc
        """,
    )
    fun findFirstPage(
        @Param("memberId") memberId: Long,
        @Param("collected") collected: Collection<ProcessStatus>,
        @Param("done") done: ProcessStatus,
        @Param("unclassifiedOnly") unclassifiedOnly: Boolean,
        limit: Limit,
    ): List<SavedItemJpaEntity>

    @Query(
        """
        select e from SavedItemJpaEntity e
        where $IN_IMPORT_LIST
          and (:unclassifiedOnly = false or (e.processStatus = :done and e.category is null))
          and $AFTER_CURSOR
        order by e.createdAt desc, e.id desc
        """,
    )
    fun findPageAfter(
        @Param("memberId") memberId: Long,
        @Param("collected") collected: Collection<ProcessStatus>,
        @Param("done") done: ProcessStatus,
        @Param("unclassifiedOnly") unclassifiedOnly: Boolean,
        @Param("afterSavedAt") afterSavedAt: Instant,
        @Param("afterId") afterId: Long,
        limit: Limit,
    ): List<SavedItemJpaEntity>

    @Query(
        """
        select count(e) from SavedItemJpaEntity e
        where $IN_IMPORT_LIST
          and (:unclassifiedOnly = false or (e.processStatus = :done and e.category is null))
        """,
    )
    fun count(
        @Param("memberId") memberId: Long,
        @Param("collected") collected: Collection<ProcessStatus>,
        @Param("done") done: ProcessStatus,
        @Param("unclassifiedOnly") unclassifiedOnly: Boolean,
    ): Long

    @Query(
        "select e.id from SavedItemJpaEntity e " +
            "where e.memberId = :memberId and e.deletedAt is null and e.processStatus = :status",
    )
    fun findIdsByStatus(@Param("memberId") memberId: Long, @Param("status") status: ProcessStatus): List<Long>

    @Query("select e from SavedItemJpaEntity e where e.memberId = :memberId and e.deletedAt is null and e.id in :ids")
    fun findMineByIds(@Param("memberId") memberId: Long, @Param("ids") ids: Collection<Long>): List<SavedItemJpaEntity>
}

/** 한 번에 담은 저장물 조회(I-7 · I-8). 회원의 저장물로 좁힌 뒤(idx_saved_item_member_created) 그때 담은 것만 고른다. */
interface SavedItemBatchJpaRepository : Repository<SavedItemJpaEntity, Long> {
    @Query(
        """
        select e.id from SavedItemJpaEntity e
        where e.memberId = :memberId and e.importBatchId = :batchId and e.deletedAt is null
          and e.processStatus in :statuses
        """,
    )
    fun findIdsIn(
        @Param("memberId") memberId: Long,
        @Param("batchId") batchId: Long,
        @Param("statuses") statuses: Collection<ProcessStatus>,
    ): List<Long>

    @Query(
        """
        select count(e) from SavedItemJpaEntity e
        where e.memberId = :memberId and e.importBatchId = :batchId and e.deletedAt is null
          and e.processStatus = :status
        """,
    )
    fun count(
        @Param("memberId") memberId: Long,
        @Param("batchId") batchId: Long,
        @Param("status") status: ProcessStatus,
    ): Long
}

/** 확인이 필요한 정보 조회(S-13). 조건은 [NEEDS_ATTENTION], 순서는 저장한 시각, ID 내림차순이다. 인덱스 idx_saved_item_member_created 를 탄다. */
interface SavedItemAttentionJpaRepository : Repository<SavedItemJpaEntity, Long> {
    @Query(
        "select e from SavedItemJpaEntity e where $NEEDS_ATTENTION and $IN_BATCH order by e.createdAt desc, e.id desc",
    )
    fun findFirstPage(
        @Param("memberId") memberId: Long,
        @Param("failed") failed: Boolean,
        @Param("failReasons") failReasons: Collection<ItemFailReason>,
        @Param("batchId") batchId: Long?,
        limit: Limit,
    ): List<SavedItemJpaEntity>

    @Query(
        """
        select e from SavedItemJpaEntity e
        where $NEEDS_ATTENTION and $IN_BATCH and $AFTER_CURSOR
        order by e.createdAt desc, e.id desc
        """,
    )
    fun findPageAfter(
        @Param("memberId") memberId: Long,
        @Param("failed") failed: Boolean,
        @Param("failReasons") failReasons: Collection<ItemFailReason>,
        @Param("batchId") batchId: Long?,
        @Param("afterSavedAt") afterSavedAt: Instant,
        @Param("afterId") afterId: Long,
        limit: Limit,
    ): List<SavedItemJpaEntity>

    @Query("select count(e) from SavedItemJpaEntity e where $NEEDS_ATTENTION and $IN_BATCH")
    fun count(
        @Param("memberId") memberId: Long,
        @Param("failed") failed: Boolean,
        @Param("failReasons") failReasons: Collection<ItemFailReason>,
        @Param("batchId") batchId: Long?,
    ): Long
}
