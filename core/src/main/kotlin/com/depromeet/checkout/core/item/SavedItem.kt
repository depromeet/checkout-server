package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.image.ImageKey
import com.depromeet.checkout.core.link.CollectLevel
import com.depromeet.checkout.core.link.Platform
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * 사용자가 저장한 링크나 이미지 한 건과 수집·분석 결과. [imageId] 가 있으면 이미지이고 링크 주소 셋이 없다. 없으면 링크이고 셋이 모두 있다.
 *
 * 분석 결과 저장과 카테고리 수정은 [SavedItemRepository] 의 조건부 UPDATE 로 한다. 이 모델을 다시 저장하지 않는다.
 */
data class SavedItem(
    val id: Long?,
    val memberId: Long,
    val originalUrl: String?,
    val normalizedUrl: String?,
    /** [normalizedUrl] 의 SHA-256 (16진수 64자). */
    val normalizedUrlHash: String?,
    val platform: Platform,
    val collectLevel: CollectLevel,
    val memo: String?,
    /** 메모를 마지막으로 쓰거나 고친 시각. 지울 때는 바꾸지 않는다. 재분류를 켤지 정한다([memoWrittenAfter]). */
    val memoWrittenAt: Instant?,
    /** 수집하거나 만든 제목. 화면에는 [displayTitle] 을 준다. */
    val title: String?,
    val ogImageUrl: String?,
    val processStatus: ProcessStatus,
    /** 정리 실패 원인. 워커가 자세한 사유는 처리 작업에 남기고 저장물에는 이 셋 중 하나만 쓴다. */
    val failCode: ItemFailReason?,
    val category: Category?,
    val categorySource: CategorySource?,
    val summary: String?,
    val categoryData: Map<String, String>?,
    val promptVersion: String?,
    /** 처음 확인한 시각. 없으면 미확인이다. 링크는 원문을, 이미지는 상세를 처음 연 때다. 채팅에서 열어도 찍는다. */
    val confirmedAt: Instant?,
    /** 북마크한 시각. 없으면 북마크가 아니다. */
    val bookmarkedAt: Instant?,
    /** 유튜브 공유 링크의 시작 시점(초). 서버는 저장만 한다. */
    val videoStartSeconds: Int?,
    val version: Long,
    val createdAt: Instant,
    val updatedAt: Instant,
    val deletedAt: Instant?,
    /** 담은 이미지([ItemImage.id]). 링크 저장물이면 null 이다. */
    val imageId: UUID? = null,
    /** 원문의 대표 이미지를 복사해 둔 파일. 주소가 며칠 뒤 만료되는 인스타그램 게시물만 있다. 화면에는 [shownThumbnailKey] 를 준다. */
    val thumbnailKey: ImageKey? = null,
    /** 어떻게 담았는지. 처음 담을 때 정하고, 같은 것을 다시 담아도 바꾸지 않는다. */
    val saveRoute: SaveRoute = SaveRoute.DIRECT,
    /** 한 번에 가져올 때 고른 곳. 그 밖의 방법이거나 고른 곳을 모르면 null 이다. */
    val importSource: ImportSource? = null,
    /** 본 횟수. 상세를 연 것과 채팅에서 원문을 바로 연 것을 센다. 아직 화면에 주지 않고 쌓기만 한다. */
    val viewCount: Int = 0,
    /** 본 횟수를 마지막으로 센 시각. 센 적이 없으면 null 이다. */
    val lastViewedAt: Instant? = null,
    /** 여러 개 한 번에 담았으면 그 [ImportBatch.id]. 하나씩 담았으면 null 이다. */
    val importBatchId: Long? = null,
) {
    init {
        if (imageId == null) {
            require(!originalUrl.isNullOrBlank()) { "원본 URL 은 비어 있을 수 없다" }
            require(!normalizedUrl.isNullOrBlank()) { "정규화 URL 은 비어 있을 수 없다" }
            require(normalizedUrlHash != null && HASH_PATTERN.matches(normalizedUrlHash)) { "URL 해시는 16진수 64자다" }
        } else {
            require(originalUrl == null && normalizedUrl == null && normalizedUrlHash == null) {
                "이미지 저장물에는 링크 주소가 없다"
            }
        }
        require(memo == null || memo.length <= MEMO_MAX) { "메모는 ${MEMO_MAX}자 이하다" }
        require(title == null || title.length <= TITLE_MAX) { "제목은 ${TITLE_MAX}자 이하다" }
        require(ogImageUrl == null || ogImageUrl.length <= OG_IMAGE_URL_MAX) {
            "이미지 주소는 ${OG_IMAGE_URL_MAX}자 이하다"
        }
        require(promptVersion == null || promptVersion.length <= CODE_MAX) { "프롬프트 버전은 ${CODE_MAX}자 이하다" }
        require((category == null) == (categorySource == null)) { "카테고리와 카테고리 출처는 함께 채운다" }
        require(videoStartSeconds == null || videoStartSeconds >= 0) { "영상 시작 시점은 0초 이상이다" }
        require(version >= 0) { "version 은 0 이상이다" }
        require(importSource == null || saveRoute == SaveRoute.BATCH) { "가져온 곳은 한 번에 가져온 저장물에만 있다" }
        require(importBatchId == null || saveRoute == SaveRoute.BATCH) { "하나씩 담은 저장물에는 한 번에 담은 기록이 없다" }
    }

    val itemType: ItemType get() = ItemType.of(imageId)

    /**
     * 화면에 주는 제목. 이미지는 만든 제목이 없으면 메모 첫 줄, 메모도 없으면 "이미지"다(spec `be/api-collection.md` 7절).
     * 웹은 제목이 없으면 주소를 글자로 보여 주므로 이미지는 비워 두지 않는다. 메모를 고치면 따라 바뀌게 저장하지 않고 만든다.
     */
    val displayTitle: String?
        get() = if (itemType == ItemType.IMAGE) title ?: memo?.lines()?.first()?.trim() ?: IMAGE_TITLE else title

    /**
     * 화면에 보일 썸네일 파일. 이름을 먼저 적고 파일을 올리므로, 파일이 아직 없을 수 있는 동안에는 주지 않는다.
     * 게시물의 제목은 파일을 복사한 뒤 글 정리 결과와 함께 저장돼, 제목이 있으면 복사가 끝난 것이다. 벡터를 만들다 정리 실패가 돼도 보인다.
     */
    val shownThumbnailKey: ImageKey? get() = thumbnailKey?.takeIf { title != null }

    /** [memberId] 회원의 저장물인지. 지웠는지는 보지 않는다. */
    fun isOwnedBy(memberId: Long): Boolean = this.memberId == memberId

    /** 지우지 않은 저장물인지. */
    fun isAlive(): Boolean = deletedAt == null

    /** 사용자가 카테고리를 직접 고를 수 있는지. 정리 완료 · 정리 실패만 된다(PRD PROCESS-02). */
    fun canChooseCategory(): Boolean = processStatus in CATEGORY_CHANGEABLE

    /**
     * 재분류 대상인지. 정리가 끝났고 AI 가 고른 기타('링크만' 포함)인 저장물이다(PRD PROCESS-02). 카테고리가 없는 것은 옛 앱이 남긴 것뿐이다.
     * 이미 재분류 중인지는 처리 작업으로, 마지막 분류 뒤 메모를 고쳤는지는 [canRequestReclassify] 로 본다.
     */
    fun canReclassify(): Boolean = processStatus == ProcessStatus.DONE && hasReclassifiableCategory()

    /**
     * 카테고리가 재분류 · 다시 정리 · 정리 실패 직후 메모 자동 분류로 바뀔 수 있는지. 아직 정해지지 않았거나 AI 가 고른 기타다
     * (카테고리를 정하지 못했거나 정리에 실패해 된 기타 포함). 직접 고른 카테고리는 무엇이든 바뀌지 않는다.
     */
    fun hasReclassifiableCategory(): Boolean =
        category == null || (category == Category.ETC && categorySource == CategorySource.AI)

    /**
     * 마지막 분류([lastClassifiedAt], 처음 정리 · 다시 정리 · 재분류 · 메모 자동 분류가 끝난 때) 뒤에 메모를 쓰거나 고쳤는지.
     * 지금 메모가 없으면 아니다(메모를 지운 것은 고친 것으로 보지 않는다). 분류한 적이 없으면([lastClassifiedAt] 가 null) 메모가 있으면 그렇다.
     */
    fun memoWrittenAfter(lastClassifiedAt: Instant?): Boolean {
        if (memo == null || memoWrittenAt == null) return false
        return lastClassifiedAt == null || memoWrittenAt.isAfter(lastClassifiedAt)
    }

    /** 재분류(S-9)를 요청할 수 있는지. 재분류 대상이고 마지막 분류 뒤에 메모를 고쳤어야 한다(PRD PROCESS-02). */
    fun canRequestReclassify(lastClassifiedAt: Instant?): Boolean =
        canReclassify() && memoWrittenAfter(lastClassifiedAt)

    /**
     * 자동 분류(재분류 · 메모 자동 분류)의 대상인가. 정리가 끝났으면 재분류 대상 카테고리(AI 기타)이고, 정리 실패면 직접 고른
     * 카테고리가 없는 것이다(메모 자동 분류, [startsMemoClassify]). 분류 중 · 마지막 결과를 보이고, 자동 분류가 오류로 끝나면 카테고리를
     * AI 가 고른 기타로 둔다(PRD PROCESS-02 '자동 분류 오류'). 직접 고른 카테고리는 그대로 둔다.
     */
    fun isAutoClassifyTarget(): Boolean = when (processStatus) {
        ProcessStatus.DONE -> hasReclassifiableCategory()
        ProcessStatus.FAILED -> categorySource != CategorySource.USER
        ProcessStatus.PENDING, ProcessStatus.PROCESSING -> false
    }

    /**
     * 메모를 [newMemo] 로 쓰거나 고칠 때 메모 자동 분류를 시작하는가(S-6, PRD PROCESS-02). 정리 실패 저장물이고 직접 고른 카테고리가 없으면
     * 실패 원인 · AI 가 고른 카테고리와 관계없이 그렇다. 메모를 지우면 하지 않는다. 하루 재분류 횟수에 세지 않는다.
     */
    fun startsMemoClassify(newMemo: String?): Boolean =
        newMemo != null && processStatus == ProcessStatus.FAILED && categorySource != CategorySource.USER

    /**
     * 처음 정리 · 다시 정리가 정리 실패로 끝날 때 실패 직후 메모로 자동 분류하는가(PRD PROCESS-02, spec `be/api-import.md` 2절).
     * 메모가 있고 카테고리가 없거나 AI 가 고른 기타면 실패 원인과 관계없이 그렇다. 기타가 아닌 카테고리와 직접 고른 카테고리는 그대로 둔다.
     * 실패로 바꾸기 전(정리 중)의 저장물로도 보므로 정리 실패 저장물에만 참인 [startsMemoClassify] 와 따로 둔다.
     */
    fun classifiesMemoOnFailure(): Boolean = memo != null && hasReclassifiableCategory()

    /** 검색 벡터를 만들 재료(요약이나 메모)가 있는지. 없으면 벡터를 만들지 않는다. */
    fun hasEmbeddingContent(): Boolean = !summary.isNullOrBlank() || !memo.isNullOrBlank()

    /** 상세(S-3) · 다시 정리(I-3)가 보는 정리 실패 원인. 정리 실패가 아니면 null, 원인이 기록되지 않은 정리 실패는 일시적 오류로 본다. */
    fun failReason(): ItemFailReason? =
        if (processStatus == ProcessStatus.FAILED) failCode ?: ItemFailReason.TEMPORARY else null

    /** 내용을 읽지 못해 링크만 남은 저장물인지(S-3 `contentUnreadable`). 메모가 있어도 그렇다. 이미지는 수집 수준이 늘 AUTO 라 아니다. */
    fun isContentUnreadable(): Boolean = isLinkOnly(processStatus, collectLevel)

    /**
     * 확인이 필요한 정보(S-13)의 어느 묶음에 드는지. 들지 않으면 null 이다(PRD 4-1 '정리가 끝나지 않은 저장물'). 목록, 묶음마다의 개수,
     * 배너 개수(S-1 · S-12 `attentionCount`)가 모두 이 기준을 쓴다. 지웠는지 · 누구 것인지는 보지 않는다.
     * 메모가 있거나 카테고리를 직접 골랐으면 들지 않는다. AI 가 고른 기타에 기타를 고르면 출처가 AI 그대로라 계속 든다. 다시 정리하는 동안에도 정리 실패라 그대로 든다.
     */
    fun attentionGroup(): AttentionGroup? = when {
        memo != null || categorySource == CategorySource.USER -> null
        failReason() in ATTENTION_FAIL_REASONS -> AttentionGroup.RETRY
        isContentUnreadable() -> AttentionGroup.MEMO
        else -> null
    }

    /**
     * 다시 정리(I-3)하는 동안 정리 실패 그대로 컬렉션에 남는지. 카테고리가 있는 정리 실패 저장물이다(spec `be/api-import.md` I-3).
     * 정리 전으로 되돌리지 않고, 정리 워커도 정리 중으로 바꾸지 않는다. 성공하면 정리 완료가 되고, 카테고리는 AI 가 고른 기타일 때만
     * 새로 찾은 것으로 바뀐다([hasReclassifiableCategory]).
     * 정리에 실패하면 카테고리가 기타라도 있어([SavedItemRepository.failProcessing]) 정리 실패는 모두 여기에 든다. 카테고리가 없는 정리 실패는
     * 배포하는 동안이나 앱을 되돌린 동안 옛 앱이 만든 것뿐이고, 정리 전으로 되돌려 다시 정리한다.
     */
    fun keepsCollectionOnRetry(): Boolean = processStatus == ProcessStatus.FAILED && category != null

    /** 사용자가 메모를 쓸 수 있는지. 정리 완료 · 정리 실패만 된다(PRD INSIGHT-05). 정리 전 · 정리 중 저장물은 상세에 들어가지 않는다. */
    fun canEditMemo(): Boolean = processStatus in MEMO_EDITABLE

    /**
     * 컬렉션(S-1 · S-2)에 들어가는지. 정리 완료 저장물과 카테고리가 있는 정리 실패 저장물이다(spec `be/api-collection.md` 2절, INSIGHT-01).
     * 정리에 실패하면 카테고리가 없던 저장물도 기타가 되어 정리 실패인 채로 들어간다. 지웠는지 · 누구 것인지는 보지 않는다.
     * [includeUnfinished] 면 정리 전 · 정리 중 · 카테고리가 없는 정리 실패도 들어가 모든 저장물이 들어간다(spec 7절, INSIGHT-01).
     */
    fun isInCollection(includeUnfinished: Boolean = false): Boolean = includeUnfinished ||
        processStatus == ProcessStatus.DONE ||
        (category != null && processStatus in COLLECTED_WITH_CATEGORY)

    /** 카드에 보여 줄 썸네일이 있는가. 이미지이거나 복사해 둔 썸네일([shownThumbnailKey])이나 썸네일 주소가 있는(빈 문자열 · 스페이스뿐인 문자열 제외) 것이다. */
    fun hasThumbnail(): Boolean = imageId != null || shownThumbnailKey != null || !ogImageUrl?.trim(' ').isNullOrEmpty()

    /**
     * 가져오기 정리 상태 목록(I-2)의 [filter] 에 들어가는지. 지웠는지 · 누구 것인지는 보지 않는다.
     * 전체 목록은 컬렉션에 들어가지 않는 저장물과 카테고리 없이 정리가 끝난 저장물(미분류)이다. 카테고리를 정하지 못하면 기타로 두므로
     * 미분류는 옛 앱이 남긴 것뿐이고, 새로 정리가 끝나거나 실패한 저장물은 두 목록에 없다.
     */
    fun isInImportList(filter: ImportFilter): Boolean = when (filter) {
        ImportFilter.ALL -> category == null || !isInCollection()
        ImportFilter.UNCLASSIFIED -> processStatus == ProcessStatus.DONE && category == null
    }

    companion object {
        /** 마지막으로 센 뒤 이 시간이 지나야 본 횟수를 다시 센다. 연속 클릭과 재전송을 거른다. */
        val VIEW_COUNT_INTERVAL: Duration = Duration.ofSeconds(3)

        const val MEMO_MAX = 200
        const val TITLE_MAX = 500
        const val OG_IMAGE_URL_MAX = 2048
        const val CODE_MAX = 30

        /** 만든 제목도 메모도 없는 이미지의 제목([displayTitle]). */
        private const val IMAGE_TITLE = "이미지"
        private val HASH_PATTERN = Regex("^[0-9a-f]{64}$")

        // 아래 셋은 지금 값이 같지만 서로 다른 규칙이라 합치지 않는다. 저장소 구현도 이 값을 쓴다.

        /** 메모를 쓸 수 있는 처리 상태([canEditMemo]). 정리 전 · 정리 중에는 쓸 수 없다(S-6 409). */
        val MEMO_EDITABLE: Set<ProcessStatus> = setOf(ProcessStatus.DONE, ProcessStatus.FAILED)

        /** 카테고리를 직접 고를 수 있는 처리 상태([canChooseCategory]). 처리 중에 고치면 PROCESSING 에 갇힐 수 있다. */
        val CATEGORY_CHANGEABLE: Set<ProcessStatus> = setOf(ProcessStatus.DONE, ProcessStatus.FAILED)

        /**
         * 카테고리가 있으면 컬렉션에 들어가는 처리 상태([isInCollection]). 가져오기 목록은 이 상태의 카테고리 있는 저장물을 뺀다.
         * 정리 완료는 카테고리가 없어도 컬렉션에 들어가므로, 이 값만으로 컬렉션을 정하지 않는다.
         */
        val COLLECTED_WITH_CATEGORY: Set<ProcessStatus> = setOf(ProcessStatus.DONE, ProcessStatus.FAILED)

        /** 정리가 끝나지 않은(정리 전 · 정리 중) 처리 상태. 채팅의 "정리 중인 저장물이 있는지"([MemberItemState])와 현황의 정리 중인 개수가 쓴다. */
        val BEING_PROCESSED: Set<ProcessStatus> = setOf(ProcessStatus.PENDING, ProcessStatus.PROCESSING)

        /** "정리하지 못했어요" 묶음([AttentionGroup.RETRY])에 드는 정리 실패 원인. 원문 접근 제한은 다시 정리해도 읽을 수 없어 뺀다. */
        val ATTENTION_FAIL_REASONS: Set<ItemFailReason> = setOf(ItemFailReason.TEMPORARY, ItemFailReason.DAILY_LIMIT)

        /** 저장 요청에서 만든다. 처리 상태는 PENDING, 분석 결과는 비어 있다. 제목은 지원하지 않는 링크의 사이트 이름만 미리 넣는다. */
        fun create(
            memberId: Long,
            originalUrl: String,
            normalizedUrl: String,
            normalizedUrlHash: String,
            platform: Platform,
            collectLevel: CollectLevel,
            memo: String?,
            now: Instant,
            title: String? = null,
            videoStartSeconds: Int? = null,
            saveRoute: SaveRoute = SaveRoute.DIRECT,
            importSource: ImportSource? = null,
            importBatchId: Long? = null,
        ): SavedItem = SavedItem(
            id = null,
            memberId = memberId,
            originalUrl = originalUrl,
            normalizedUrl = normalizedUrl,
            normalizedUrlHash = normalizedUrlHash,
            platform = platform,
            collectLevel = collectLevel,
            memo = memo,
            memoWrittenAt = memo?.let { now },
            title = title,
            ogImageUrl = null,
            processStatus = ProcessStatus.PENDING,
            failCode = null,
            category = null,
            categorySource = null,
            summary = null,
            categoryData = null,
            promptVersion = null,
            confirmedAt = null,
            bookmarkedAt = null,
            videoStartSeconds = videoStartSeconds,
            version = 0,
            createdAt = now,
            updatedAt = now,
            deletedAt = null,
            saveRoute = saveRoute,
            importSource = importSource,
            importBatchId = importBatchId,
        )

        /**
         * 올린 이미지를 담는다(I-7 · I-11). 이미지 내용을 AI 로 정리하는 기능이 없어, 메모가 없으면 할 일이 없어 정리가 끝난 기타(AI)로 만든다.
         * 메모가 있으면 링크처럼 정리 전으로 만든다. 정리가 끝난 것으로 만들면 카테고리를 고르는 정리를 거치지 않고, 메모 벡터를 못 만들어도
         * 화면에 드러나지 않아 사용자가 다시 정리할 수 없다.
         */
        fun createImage(
            memberId: Long,
            imageId: UUID,
            memo: String?,
            now: Instant,
            saveRoute: SaveRoute = SaveRoute.DIRECT,
            importBatchId: Long? = null,
        ): SavedItem = SavedItem(
            id = null,
            memberId = memberId,
            originalUrl = null,
            normalizedUrl = null,
            normalizedUrlHash = null,
            platform = Platform.OTHER,
            collectLevel = CollectLevel.AUTO,
            memo = memo,
            memoWrittenAt = memo?.let { now },
            title = null,
            ogImageUrl = null,
            processStatus = if (memo == null) ProcessStatus.DONE else ProcessStatus.PENDING,
            failCode = null,
            category = if (memo == null) Category.ETC else null,
            categorySource = if (memo == null) CategorySource.AI else null,
            summary = null,
            categoryData = null,
            promptVersion = null,
            confirmedAt = null,
            bookmarkedAt = null,
            videoStartSeconds = null,
            version = 0,
            createdAt = now,
            updatedAt = now,
            deletedAt = null,
            imageId = imageId,
            saveRoute = saveRoute,
            importBatchId = importBatchId,
        )
    }
}

/** 저장물의 종류. */
enum class ItemType {
    LINK,
    IMAGE,
    ;

    companion object {
        fun of(imageId: UUID?): ItemType = if (imageId == null) LINK else IMAGE
    }
}

/** 화면에 보이는 처리 상태. 최초 처리와 재시도만 반영한다. */
enum class ProcessStatus { PENDING, PROCESSING, DONE, FAILED }

enum class CategorySource { AI, USER }
