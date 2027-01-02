package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.image.ImageKey
import com.depromeet.checkout.core.link.LinkSites
import com.depromeet.checkout.core.link.Platform
import com.depromeet.checkout.core.link.RegistrableDomains
import java.time.Instant
import java.util.UUID

// 컬렉션 조회 모델. 컬렉션에는 지우지 않은 내 저장물 중 정리 완료 저장물과 카테고리가 있는 정리 실패 저장물이 들어간다
// (`SavedItem.isInCollection`, spec `be/api-collection.md` 2절).

/**
 * 저장물 카드 하나.
 * 저장소는 [platformName] 을 null 로 주고, 서비스가 [withPlatformName] 으로 채운다. 등록 도메인 계산이 경계 인터페이스라서다.
 * [classifying] · [retrying] 도 저장소는 거짓으로 주고 서비스가 [withProgress] 로 채운다. 처리 작업을 읽어야 정할 수 있어서다.
 */
data class ItemCard(
    val itemId: Long,
    val title: String?,
    val thumbnailUrl: String?,
    val platform: Platform,
    val savedAt: Instant,
    val memo: String?,
    /** 링크는 원문을, 이미지는 상세를 연 적이 있다. 거짓이면 "미확인". */
    val confirmed: Boolean,
    val bookmarked: Boolean,
    /** 원문 주소. 이미지면 저장소는 null 로 주고 서비스가 [withImageUrl] 로 채운다. */
    val originalUrl: String?,
    val platformName: String?,
    /** 저장된 카테고리. 분석이 끝나면 정리 중에도 있어, 정리 중인지는 [processStatus] 로 본다. 오류로 끝난 자동 분류는 저장하기 전에도 기타다([withProgress]). */
    val category: Category?,
    val processStatus: ProcessStatus,
    /** 이미지 저장물이면 담은 이미지([ItemImage.id]). */
    val imageId: UUID? = null,
    /** 복사해 둔 썸네일. 있으면 서비스가 여는 주소를 만들어 [thumbnailUrl] 에 채운다. */
    val thumbnailKey: ImageKey? = null,
    /** 자동 분류(재분류 · 메모 자동 분류) 중이다. 상세 `reclassify` 의 `IN_PROGRESS` 와 같다. */
    val classifying: Boolean = false,
    /** 카테고리가 있는 정리 실패 저장물을 다시 정리하는 중이다. 상세 `retry` 의 `IN_PROGRESS` 와 같다. */
    val retrying: Boolean = false,
) {
    val itemType: ItemType get() = ItemType.of(imageId)

    val cardType: ItemCardType get() = ItemCardType.of(title, thumbnailUrl)

    /** 원문 주소로 정한 화면 이름([LinkSites.platformName])을 채운 카드. 이미지는 원문 주소가 저장소 주소라 이름을 두지 않는다. */
    fun withPlatformName(domains: RegistrableDomains): ItemCard {
        val link = originalUrl?.takeIf { itemType == ItemType.LINK } ?: return this
        return copy(platformName = LinkSites.platformName(link, domains))
    }

    /** 담은 이미지를 여는 주소를 채운 카드. 썸네일과 원문 주소가 같은 이미지다(spec `be/api-collection.md` 7절). */
    fun withImageUrl(url: String): ItemCard = copy(thumbnailUrl = url, originalUrl = url)

    /** 작업으로 정한 진행 상태를 채운 카드. 자동 분류가 오류로 끝났으면 상세처럼 카테고리가 기타다. */
    fun withProgress(progress: ItemCollectionProgress): ItemCard = copy(
        category = if (itemId in progress.fallenToEtc) Category.ETC else category,
        classifying = itemId in progress.classifying,
        retrying = itemId in progress.retrying,
    )

    companion object {
        /** 플랫폼 이름과 이미지 주소는 비어 있다. 서비스가 채운다. */
        fun of(item: SavedItem) = ItemCard(
            itemId = checkNotNull(item.id) { "저장한 저장물만 카드로 만든다" },
            title = item.displayTitle,
            thumbnailUrl = item.ogImageUrl,
            platform = item.platform,
            savedAt = item.createdAt,
            memo = item.memo,
            confirmed = item.confirmedAt != null,
            bookmarked = item.bookmarkedAt != null,
            originalUrl = item.originalUrl,
            platformName = null,
            category = item.category,
            processStatus = item.processStatus,
            imageId = item.imageId,
            thumbnailKey = item.shownThumbnailKey,
        )
    }
}

/** 현황 카드(S-1). 모든 값을 같은 시점에 읽는다. */
data class ItemCollectionSummary(
    val totalCount: Long,
    val unconfirmedCount: Long,
    val bookmarkedCount: Long,
    /** 최근 저장순. */
    val recent: List<ItemCard>,
    /** 미확인 저장물 중 가장 최근에 저장한 시각. 썸네일 여부와 상관없다. 미확인이 없으면 null. */
    val unconfirmedLastSavedAt: Instant?,
    /** 이미지이거나 썸네일(주소나 복사한 파일. 빈 문자열 · 스페이스뿐인 주소 제외)이 있는 미확인 저장물 중 가장 최근에 저장한 것의 썸네일. 그런 저장물이 없으면 null. */
    val unconfirmedThumbnailUrl: String?,
    /** 위 저장물이 이미지면 담은 이미지. 이때 저장소는 [unconfirmedThumbnailUrl] 을 null 로 주고 서비스가 채운다. */
    val unconfirmedThumbnailImageId: UUID? = null,
    /** 위 저장물의 썸네일이 복사해 둔 파일이면 그 파일. 서비스가 [unconfirmedThumbnailUrl] 을 채운다. */
    val unconfirmedThumbnailKey: ImageKey? = null,
    /**
     * 정리 중인 저장물 수. 저장소는 정리 전 · 정리 중만 세고, 서비스가 분류 중 · 다시 정리 중을 더하고 자동으로 한 번 더 정리하기를 기다리는 것을 뺀다.
     */
    val inProgressCount: Long = 0,
    /** 카테고리마다 하나, [Category] 순서. 0개인 것도 있다. 저장소는 비워 주고 서비스가 [ItemCategoryCount] 로 채운다. */
    val categories: List<ItemCategorySummary> = emptyList(),
    /** 확인이 필요한 정보 수([ItemAttentionCounts.total]). 저장소는 0 으로 주고 서비스가 채운다. */
    val attentionCount: Long = 0,
)

/** 현황의 카테고리 하나. [thumbnailUrl] 은 썸네일이 있는 가장 최근 저장물의 것이고, 없으면 null 이다. */
data class ItemCategorySummary(val category: Category, val count: Long, val thumbnailUrl: String?)

/** 저장소가 센 카테고리 하나. [latestWithThumbnail] 은 썸네일이 있는([SavedItem.hasThumbnail]) 가장 최근 저장물이다. */
data class ItemCategoryCount(val category: Category, val count: Long, val latestWithThumbnail: SavedItem?) {
    /** 이 카테고리로 볼 저장물 [items] 를 더한 것. */
    fun plus(items: List<SavedItem>): ItemCategoryCount = copy(
        count = count + items.size,
        latestWithThumbnail = (items.filter { it.hasThumbnail() } + listOfNotNull(latestWithThumbnail))
            .maxWithOrNull(compareBy<SavedItem> { it.createdAt }.thenBy { it.id }),
    )
}

/** 처리 작업으로 정한 컬렉션 저장물의 진행 상태. 값은 저장물 ID 다. */
data class ItemCollectionProgress(
    val classifying: Set<Long>,
    val retrying: Set<Long>,
    /** 자동 분류가 오류로 끝나(5분을 넘긴 것 포함) 기타로 보이지만 아직 그렇게 저장하지 않은 저장물. */
    val fallenToEtc: Set<Long>,
    /** 자동으로 한 번 더 정리하기를 기다리는 정리 전 저장물. 정리를 시작하면 빠진다. */
    val waitingAutoRetry: Set<Long>,
) {
    /** 분류 중이거나 다시 정리 중인 저장물 수. 둘 다여도 한 번만 센다. */
    val count: Int get() = (classifying + retrying).size
}

/**
 * 목록(S-2)에서 [ItemFilter] 와 함께 쓰는 조건. null 이면 거르지 않는다. 커서에도 들어가 같은 조건으로만 이어 받는다([ItemCursor]).
 */
data class ItemListCondition(
    /** 정리가 끝나지 않은 저장물도 본다. */
    val includeUnfinished: Boolean = false,
    /** 현황의 카테고리별 개수([ItemCollectionSummary.categories])와 같은 기준이다. 정리 전 · 정리 중 저장물은 카테고리가 있어도 넣지 않는다. */
    val category: Category? = null,
    val itemType: ItemType? = null,
    /** 참이면 확인한 것만, 거짓이면 미확인만. [ItemFilter.UNCONFIRMED] 와 함께면 둘 다 만족하는 것만이다. */
    val confirmed: Boolean? = null,
)

/** 목록의 탭과 "미확인만 보기"가 쓰는 개수(S-2). 저마다 그 화면 요소가 바꾸는 조건을 빼고 센다. */
data class ItemListCounts(
    /** 필터와 카테고리를 만족하는 링크. */
    val link: Long,
    /** 필터와 카테고리를 만족하는 이미지. */
    val image: Long,
    /** 필터와 카테고리와 종류를 만족하는 미확인. */
    val unconfirmed: Long,
)

/** 목록 한 페이지(S-2). [count] 와 [counts] 는 첫 페이지에만 있다. [nextCursor] 가 null 이면 끝이다. */
data class ItemCardPage(
    val count: Long?,
    val items: List<ItemCard>,
    val nextCursor: ItemCursor?,
    val counts: ItemListCounts? = null,
)

/** 카드의 정리 상태 확인(S-12). [items] 는 요청한 ID 순서다. */
data class ItemCardStatus(
    val items: List<ItemCard>,
    /** 확인이 필요한 정보 수([ItemAttentionCounts.total]). */
    val attentionCount: Long,
)

/** 확인이 필요한 정보의 묶음마다의 개수. */
data class ItemAttentionCounts(val retry: Long, val memo: Long) {
    val total: Long get() = retry + memo
}

/** 확인이 필요한 정보 하나. [failReason] 과 [retry] 는 상세(S-3)와 같은 값이다. */
data class ItemAttention(val card: ItemCard, val failReason: ItemFailReason?, val retry: ItemRetryState)

/** 확인이 필요한 정보(S-13) 한 페이지. [counts] 는 첫 페이지에만 있다. [nextCursor] 가 null 이면 끝이다. */
data class ItemAttentionPage(
    val counts: ItemAttentionCounts?,
    val items: List<ItemAttention>,
    val nextCursor: ItemCursor?,
)
