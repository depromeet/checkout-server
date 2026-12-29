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
 * 저장물 카드 하나. 카테고리는 넣지 않는다.
 * 저장소는 [platformName] 을 null 로 주고, 서비스가 [withPlatformName] 으로 채운다. 등록 도메인 계산이 경계 인터페이스라서다.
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
    /** 이미지 저장물이면 담은 이미지([ItemImage.id]). */
    val imageId: UUID? = null,
    /** 복사해 둔 썸네일. 있으면 서비스가 여는 주소를 만들어 [thumbnailUrl] 에 채운다. */
    val thumbnailKey: ImageKey? = null,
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
)

/** 목록 한 페이지(S-2). [count] 는 첫 페이지에만 있다. [nextCursor] 가 null 이면 끝이다. */
data class ItemCardPage(val count: Long?, val items: List<ItemCard>, val nextCursor: ItemCursor?)
