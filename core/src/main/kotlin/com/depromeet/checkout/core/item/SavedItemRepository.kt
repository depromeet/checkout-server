package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.image.ImageKey
import java.time.Instant
import java.util.UUID

interface SavedItemRepository {
    /** 삭제되지 않은 같은 링크(회원, URL 해시)가 있으면 삽입하지 않고 기존 저장물 ID 를 돌려준다. 이미지는 늘 삽입한다. */
    fun insert(item: SavedItem): SavedItemInsertResult

    /**
     * 삭제된 저장물도 돌려준다. 워커가 [SavedItem.deletedAt] 을 보고 작업을 `ITEM_DELETED` 로 끝내려면 필요하다.
     * 사용자에게 보여 주는 조회는 [SavedItem.deletedAt] 이 있으면 없는 것으로 다룬다.
     */
    fun findById(id: Long): SavedItem?

    /**
     * 저장물 행을 잠그고(`for update`) 돌려준다. 호출한 쪽의 트랜잭션 안에서 부른다. 트랜잭션이 끝날 때까지 이 저장물을 바꾸는
     * 요청(메모 · 삭제 등)이 기다리므로, 읽은 내용으로 정한 일을 그 내용이 바뀌기 전에 저장할 수 있다.
     * 같은 트랜잭션에서 앞서 읽은 저장물이어도 DB 의 지금 값을 준다.
     */
    fun findByIdLocked(id: Long): SavedItem?

    /** [ids] 의 저장물. 지운 것도, 누구 것인지도 가리지 않고 준다. 행이 없는 ID 는 빠진다. 순서는 정하지 않는다. */
    fun findByIds(ids: Collection<Long>): List<SavedItem>

    /** 회원의 저장물 상태(저장물 유무, 정리 중 여부). 지운 저장물은 세지 않는다. */
    fun findMemberState(memberId: Long): MemberItemState

    /** 회원이 저장한, 지우지 않은 같은 링크(URL 해시). 없으면 null. */
    fun findActiveByUrlHash(memberId: Long, normalizedUrlHash: String): SavedItem?

    /** [normalizedUrlHashes] 중 회원이 저장한, 지우지 않은 링크의 URL 해시. */
    fun findActiveUrlHashes(memberId: Long, normalizedUrlHashes: Set<String>): Set<String>

    /** [memberIds] 회원들이 [since] 이후에 만든 링크 저장물 수. 지운 저장물도 센다(일주일 저장 한도). 이미지는 세지 않는다. */
    fun countCreatedSince(memberIds: Collection<Long>, since: Instant): Long

    /**
     * 작업 시작 때 읽은 [expectedVersion] 이 그대로이고 삭제되지 않았을 때만 결과를 반영하고 version 을 올린다.
     * 갱신한 행 수(0 또는 1)를 돌려준다. 0 이면 다시 읽어 판단한다.
     */
    fun saveAnalysisResult(id: Long, expectedVersion: Long, result: AnalysisResult, now: Instant): Int

    /**
     * 사용자가 카테고리를 직접 고른다(S-7). 처리 상태가 DONE·FAILED 이고 삭제되지 않았을 때만 바꾼다.
     * 출처는 USER 로 바꾸고 version 을 올린다. 상세 정보는 그 카테고리의 것이라 카테고리가 바뀔 때만 비운다. 갱신한 행 수를 돌려준다.
     *
     * 처리 작업을 만들지 않고, 진행 중인 작업(자동 분류)이 있어도 바꾼다. version 이 올라가므로 나중에 끝난 분석 · 분류는
     * [saveAnalysisResult] 에서 0 을 받고, 다시 읽어 USER 카테고리를 빼고 반영한다.
     */
    fun changeCategory(id: Long, category: Category, now: Instant): Int

    /**
     * 자동 분류가 오류로 끝나 카테고리를 AI 가 고른 기타로 둔다([SavedItem.isAutoClassifyTarget]). 지우지 않았고 자동 분류 대상일 때만
     * 바꾼다. 상세 정보는 비우고 version 을 올린다. 처리 상태는 그대로다. 갱신한 행 수를 돌려준다.
     */
    fun fallBackToEtc(id: Long, now: Instant): Int

    /**
     * 정리 전(PENDING) 저장물을 정리 중(PROCESSING)으로 바꾼다. 정리 작업이 실행을 잡을 때 부른다. 그사이 정리 5분 마감으로 정리 실패가
     * 됐거나 지운 저장물은 바꾸지 않는다. 갱신한 행 수(0 또는 1)를 돌려준다.
     */
    fun startProcessing(id: Long, now: Instant): Int

    /**
     * 화면 처리 상태를 바꾼다. version 은 올리지 않는다. 삭제된 저장물은 바꾸지 않는다. 갱신한 행 수를 돌려준다.
     * 지금 상태는 검사하지 않는다. 처리 작업 전이(3, 4, 6)가 성공한 뒤에만 부른다. 정리 실패로 끝낼 때는 [failProcessing] 을 쓴다.
     */
    fun updateProcessStatus(id: Long, status: ProcessStatus, failCode: ItemFailReason?, now: Instant): Int

    /**
     * 처음 정리 · 다시 정리를 정리 실패로 끝낸다. 카테고리가 없으면 같은 UPDATE 에서 AI 가 고른 기타로 두고 version 을 올려, 정리 실패인 채로
     * 컬렉션에 들어가게 한다(PRD PROCESS-02). 카테고리가 있으면 카테고리 · version 은 그대로다. 메모는 바꾸지 않는다.
     * 삭제된 저장물은 바꾸지 않는다. 갱신한 행 수를 돌려준다.
     */
    fun failProcessing(id: Long, reason: ItemFailReason, now: Instant): Int

    /** 주제어를 [keywords] 로 바꾼다. 중복은 앞의 것만 남기고, 순서는 목록 순서다. */
    fun replaceKeywords(savedItemId: Long, keywords: List<String>, now: Instant): List<SavedItemKeyword>

    fun findKeywords(savedItemId: Long): List<SavedItemKeyword>

    /**
     * 저장물의 임베딩을 저장한다. 같은 저장물의 행이 있으면 [SavedItemEmbedding.savedItemVersion] 이 더 클 때만 덮어쓴다.
     * 저장했거나 덮어썼으면 true, 기존 행이 같거나 더 새 버전이라 그대로 두었으면 false.
     */
    fun saveEmbedding(embedding: SavedItemEmbedding): Boolean

    /** 저장물 하나의 임베딩. 없으면 null 이다. */
    fun findEmbedding(savedItemId: Long): SavedItemEmbedding?

    /**
     * 저장물의 임베딩이 [savedItemVersion] 이하 버전으로 만든 것이면 지운다. 더 새 버전으로 만든 임베딩은 그대로 둔다.
     * 지웠으면 true.
     */
    fun deleteEmbeddingUpTo(savedItemId: Long, savedItemVersion: Long): Boolean

    /**
     * 채팅 검색 대상. [memberId] 의 지우지 않은 저장물의 임베딩만 돌려준다. 다른 회원의 저장물과 지운 저장물은 절대 넣지 않는다.
     * 유사도는 앱에서 계산한다(지금 규모에서는 회원의 벡터를 모두 읽는다).
     */
    fun findEmbeddings(memberId: Long): List<SavedItemEmbedding>

    // 아래 컬렉션 조회는 컬렉션에 들어가는([SavedItem.isInCollection]) 지우지 않은 [memberId] 의 저장물만 본다. 순서는 저장한 시각, ID 내림차순이다.
    // includeUnfinished 면 정리가 끝나지 않은 저장물도 함께 본다.

    /**
     * 현황 카드(S-1). 개수 셋, 최근 목록, 미확인 저장 시각과 썸네일, 정리 중인 개수를 한 시점(같은 스냅샷)에서 읽는다.
     * 정리 중인 개수는 [includeUnfinished] 와 상관없이 정리 전 · 정리 중([SavedItem.BEING_PROCESSED])을 센다.
     */
    fun findCollectionSummary(
        memberId: Long,
        recentLimit: Int,
        includeUnfinished: Boolean = false,
    ): ItemCollectionSummary

    /**
     * [filter] 와 [condition] 을 모두 만족하는 카드를 [after] 보다 뒤(오래된 것)부터 [limit] 개까지. [after] 가 null 이면 처음부터.
     * 카테고리로 거를 때 [fallenToEtc]([ItemCollectionProgress.fallenToEtc])는 저장된 카테고리 대신 기타로 본다. 카드의 카테고리는 저장된 값 그대로 준다.
     */
    fun findCards(
        memberId: Long,
        filter: ItemFilter,
        after: ItemCursor?,
        limit: Int,
        condition: ItemListCondition = ItemListCondition(),
        fallenToEtc: Set<Long> = emptySet(),
    ): List<ItemCard>

    /** [findCards] 와 같은 기준의 전체 개수. */
    fun countCards(
        memberId: Long,
        filter: ItemFilter,
        condition: ItemListCondition = ItemListCondition(),
        fallenToEtc: Set<Long> = emptySet(),
    ): Long

    /**
     * 카테고리별 개수와 썸네일이 있는 가장 최근 저장물(S-1). 카테고리가 있고 정리가 끝났거나 실패한 것만 세고 [except] 는 뺀다.
     * 없는 카테고리는 빠진다. 순서는 정하지 않는다.
     */
    fun findCategoryCounts(memberId: Long, except: Set<Long>): List<ItemCategoryCount>

    /** [since] 이후(같은 시각 포함)에 저장한 것만 센 카테고리별 개수(S-15). 세는 기준은 [findCategoryCounts] 와 같다. 없는 카테고리는 빠진다. */
    fun countByCategorySince(memberId: Long, since: Instant, except: Set<Long>): Map<Category, Long>

    /**
     * [countByCategorySince] 가 [category] 로 센 저장물 중 썸네일이 있는([SavedItem.hasThumbnail]) 것을 저장한 시각, ID 내림차순으로
     * [limit] 개까지(S-15).
     */
    fun findRecentWithThumbnail(
        memberId: Long,
        category: Category,
        since: Instant,
        except: Set<Long>,
        limit: Int,
    ): List<SavedItem>

    // 아래 둘은 확인이 필요한 정보([SavedItem.attentionGroup])인, 지우지 않은 [memberId] 의 저장물만 본다.

    // [batchId] 가 있으면 그때 한 번에 담은 것만 본다.

    /** [group] 에 드는 저장물을 저장한 시각, ID 내림차순으로 [after] 보다 뒤(오래된 것)부터 [limit] 개까지. [after] 가 null 이면 처음부터. */
    fun findAttentionItems(
        memberId: Long,
        group: AttentionGroup,
        after: ItemCursor?,
        limit: Int,
        batchId: Long? = null,
    ): List<SavedItem>

    /** 묶음마다의 개수. [findAttentionItems] 와 같은 기준이다. 두 개수는 한 시점(같은 스냅샷)에서 센다. */
    fun countAttention(memberId: Long, batchId: Long? = null): ItemAttentionCounts

    // 아래 둘은 한 번에 담은([SavedItem.importBatchId]) 지우지 않은 [memberId] 의 저장물만 본다.

    /** 정리가 끝나지 않은(정리 전 · 정리 중, [SavedItem.BEING_PROCESSED]) 저장물의 ID. 순서는 정하지 않는다. */
    fun findUnfinishedIdsInBatch(memberId: Long, batchId: Long): List<Long>

    /** 정리 실패인 저장물 수. */
    fun countFailedInBatch(memberId: Long, batchId: Long): Long

    /**
     * 저장물을 지운다(소프트 딜리트). 삭제 시각만 채우고 version 은 올리지 않는다. 행은 남긴다.
     * 같은 트랜잭션에서 그 저장물의 임베딩을 지워 다음 질문부터 채팅 검색에 나오지 않게 한다.
     * 이미 지운 저장물이면 아무것도 바꾸지 않는다. 갱신한 행 수(0 또는 1)를 돌려준다.
     */
    fun delete(id: Long, now: Instant): Int

    // 아래 확인 · 북마크는 그 컬럼만 바꾸고 version · 수정 시각은 그대로 둔다. 지운 저장물은 바꾸지 않는다.
    // 이미 그 상태면 아무것도 바꾸지 않고 0 을 돌려준다. 몇 번 불러도 결과가 같다.

    /** 링크는 원문을, 이미지는 상세를 처음 열면 확인 시각을 채운다. 이미 확인이면 처음 시각을 그대로 둔다. */
    fun confirm(id: Long, now: Instant): Int

    /** 북마크를 켠다. 이미 켜져 있으면 처음 시각을 그대로 둔다. */
    fun bookmark(id: Long, now: Instant): Int

    /** 북마크를 끈다. */
    fun unbookmark(id: Long): Int

    /**
     * 본 횟수를 1 올리고 마지막으로 센 시각을 [now] 로 바꾼다. 마지막으로 센 지 [SavedItem.VIEW_COUNT_INTERVAL] 이 지나지 않았으면 세지 않는다.
     * 확인 · 북마크처럼 version · 수정 시각은 그대로 두고, 지운 저장물은 바꾸지 않는다. 갱신한 행 수(0 또는 1)를 돌려준다.
     */
    fun addView(id: Long, now: Instant): Int

    /**
     * 사용자가 메모를 쓰고 고치고 지운다(S-6). 처리 상태가 DONE·FAILED 이고 삭제되지 않았고 지금 메모와 다를 때만 바꾼다.
     * 메모와 수정 시각만 바꾸고 version 을 올린다. 메모를 쓰거나 고치면 메모 시각([SavedItem.memoWrittenAt])도 채우고, 지우면 그대로 둔다.
     * 카테고리는 건드리지 않는다. 갱신한 행 수를 돌려준다.
     * 같은 값을 조건에 넣은 것은 같은 메모가 동시에 와도 version 이 한 번만 오르게 하려는 것이다. 뒤에 온 UPDATE 는 앞의 커밋을
     * 기다린 뒤 새 행으로 조건을 다시 보고 0 을 받는다(PostgreSQL READ COMMITTED).
     */
    fun updateMemo(id: Long, memo: String?, now: Instant): Int

    // 아래 가져오기 조회(I-2 · I-5)는 지우지 않은 [memberId] 의 저장물만 본다. 카드는 서비스가 [ImportCard.of] 로 만든다.

    /**
     * 정리 상태 목록(I-2). [filter] 에 들어가는 저장물([SavedItem.isInImportList])을 저장한 시각, ID 내림차순으로
     * [after] 보다 뒤(오래된 것)부터 [limit] 개까지. [after] 가 null 이면 처음부터.
     */
    fun findImportItems(memberId: Long, filter: ImportFilter, after: ItemCursor?, limit: Int): List<SavedItem>

    /** 정리 상태 목록(I-2) 두 개의 개수. [findImportItems] 와 같은 기준이다. 두 개수는 한 시점(같은 스냅샷)에서 센다. */
    fun countImportItems(memberId: Long): ImportCounts

    /** 지우지 않은 [memberId] 의 정리 전(PENDING) 저장물 ID. 순서는 정하지 않는다. */
    fun findPendingIds(memberId: Long): List<Long>

    /** 정리 상태 확인(I-5). [ids] 중 지우지 않은 내 저장물을 처리 상태와 관계없이 준다. 순서는 정하지 않는다. */
    fun findMineByIds(memberId: Long, ids: Collection<Long>): List<SavedItem>

    /**
     * 다시 정리(I-3). 정리 실패이고 지우지 않은 저장물만 정리 전으로 되돌리고 실패 원인을 비운다. version · 카테고리 · 메모는 그대로다.
     * 갱신한 행 수(0 또는 1)를 돌려준다.
     */
    fun resetForRetry(id: Long, now: Instant): Int

    /** 지우지 않은 정리 중(PROCESSING) 저장물의 ID. 정리 5분 마감 후보다. ID 순서로 [limit] 개까지. */
    fun findProcessingIds(limit: Int): List<Long>

    /**
     * 정리 5분 마감. 정리 완료가 아니고 지우지 않은 저장물을 정리 실패(일시적 오류)로 바꾼다. 카테고리는 [failProcessing] 과 같게 둔다.
     * 그사이 정리 완료가 됐으면 바꾸지 않는다. 갱신한 행 수(0 또는 1)를 돌려준다.
     */
    fun failByDeadline(id: Long, now: Instant): Int

    // 아래 둘은 멈춘 저장물을 다시 챙기는 예약 작업의 후보다. 회원을 가리지 않는다. 지우지 않은 저장물을 ID 순서로 [afterId] 보다 큰 것부터
    // [limit] 개까지 준다. 다시 챙기지 않을 저장물이 앞을 채워도 뒤의 것까지 이어서 읽게 하려고 ID 로 끊는다.

    /** 정리 전(PENDING) 저장물. 정리 작업이 진행 중인지는 보지 않는다. */
    fun findPendingIdsAfter(afterId: Long, limit: Int): List<Long>

    /**
     * 정리가 끝난 저장물 중 벡터로 만들 내용([SavedItem.hasEmbeddingContent])이 있는데 벡터가 없거나, 벡터를 만든 version 이 지금보다 낮은 것.
     * 넓게 고른 후보다. 카테고리만 바뀐 것도 들어 있어, 정말 다시 만들지는 부르는 쪽이 정한다([EmbeddingRecreation]).
     */
    fun findIdsWithoutFreshEmbeddingAfter(afterId: Long, limit: Int): List<Long>

    // 아래는 올린 이미지(I-10 · I-11)다. 담은 뒤에는 저장물이 [SavedItem.imageId] 로 가리킨다.

    fun insertImage(image: ItemImage)

    fun findImage(id: UUID): ItemImage?

    /** 없는 이미지는 빠진다. 순서는 정하지 않는다. */
    fun findImages(ids: Set<UUID>): List<ItemImage>

    /** [ids] 의 이미지 파일 이름. 없는 이미지는 빠진다. */
    fun findImageKeys(ids: Collection<UUID>): Map<UUID, ImageKey>

    /** 이 이미지를 담은 저장물. 지운 것도 준다. */
    fun findByImageId(imageId: UUID): SavedItem?

    /** [imageIds] 중 이미 담은 이미지. 담은 뒤 지운 것도 준다. */
    fun findUsedImageIds(imageIds: Set<UUID>): Set<UUID>

    /** [contentHashes] 중 회원이 담은, 지우지 않은 이미지의 것. */
    fun findActiveImageHashes(memberId: Long, contentHashes: Set<String>): Set<String>

    /** 회원이 담은, 지우지 않은 같은 이미지(내용 해시). 여러 개면 먼저 담은 것이다. 없으면 null. */
    fun findActiveByImageHash(memberId: Long, contentHash: String): SavedItem?

    /** [memberIds] 회원들이 [since] 이후에 담은 이미지 수. 지운 저장물도 센다(일주일 한도). */
    fun countImagesCreatedSince(memberIds: Collection<Long>, since: Instant): Long

    /** 파일을 지울 이미지. 지운 저장물의 이미지와, [uploadedBefore] 전에 업로드만 하고 저장하지 않은 이미지다. 오래된 것부터 [limit] 개까지. */
    fun findRemovableImages(uploadedBefore: Instant, limit: Int): List<ItemImage>

    /** 이미지 기록을 지운다. 파일을 먼저 지우고 부른다. 없으면 아무것도 하지 않는다. */
    fun deleteImage(id: UUID)

    // 아래는 원문의 대표 이미지를 복사한 썸네일 파일이다. 처리 상태 · version · 수정 시각은 바꾸지 않는다.

    /**
     * 썸네일 파일 이름을 적고 저장물이 쓰는 이름을 돌려준다. 이미 있으면 [key] 대신 있던 이름이다. 다시 실행한 작업이 같은 파일에 덮어쓰게 해
     * 아무도 모르는 파일을 남기지 않는다. 지운 저장물이면 적지 않고 null 이다.
     */
    fun assignThumbnailKey(id: Long, key: ImageKey): ImageKey?

    /** 썸네일 파일 이름을 비운다. 지운 저장물도 비운다. */
    fun clearThumbnailKey(id: Long)

    /** 지운 저장물에 지우지 못한 파일 이름을 다시 적어 [findRemovableThumbnails] 가 찾게 한다. 지우지 않은 저장물은 바꾸지 않는다. */
    fun restoreRemovableThumbnailKey(id: Long, key: ImageKey)

    /** 지운 저장물에 남은 썸네일. ID 순서로 [limit] 개까지. */
    fun findRemovableThumbnails(limit: Int): List<ItemThumbnail>

    // 아래 넷은 탈퇴한 회원의 보관 기간이 끝나 데이터를 지울 때만 부른다.

    /** [memberId] 가 올린 모든 이미지. 업로드만 하고 저장하지 않은 것도 들어 있다. */
    fun findImagesOf(memberId: Long): List<ItemImage>

    /** [memberId] 의 모든 썸네일. 지운 저장물의 것도 들어 있다. */
    fun findThumbnailsOf(memberId: Long): List<ItemThumbnail>

    /** [memberId] 의 모든 저장물 ID. 지운 것도 들어 있다. */
    fun findIdsIncludingDeleted(memberId: Long): List<Long>

    /**
     * [memberId] 의 저장물 행을 지운 것까지 모두 없앤다. 키워드 · 임베딩도 함께 없앤다. 되돌릴 수 없다. 없앤 저장물 수를 돌려준다.
     * 사용자가 저장물을 지울 때는 [delete] 를 쓴다.
     */
    fun purge(memberId: Long): Int
}
