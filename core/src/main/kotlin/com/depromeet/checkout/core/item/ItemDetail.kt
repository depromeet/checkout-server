package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.link.LinkSites
import com.depromeet.checkout.core.link.Platform
import com.depromeet.checkout.core.link.RegistrableDomains
import java.time.Instant

/** 저장물 상세(S-3, 조회 모델). 정리 상태와 관계없이 만든다. */
data class ItemDetail(
    val itemId: Long,
    val itemType: ItemType,
    val title: String?,
    /** 정리할 때 AI 가 만든 요약. 없으면 null 이다(원문 내용을 읽지 못한 저장물 등). */
    val summary: String?,
    val thumbnailUrl: String?,
    val platform: Platform,
    /** 화면에 보이는 플랫폼 이름. 사용자가 넣은 주소의 도메인으로 정한다([LinkSites.platformName], 표에 없으면 등록 도메인). */
    val platformName: String?,
    val savedAt: Instant,
    /** 원문 보기로 여는 주소. 유튜브 시작 시점을 붙인 값이다. 이미지면 담은 이미지를 여는 주소다. */
    val originalUrl: String,
    val confirmed: Boolean,
    val bookmarked: Boolean,
    val memo: String?,
    val category: Category?,
    val processStatus: ProcessStatus,
    val failReason: ItemFailReason?,
    val retry: ItemRetryState,
    val linkOnly: Boolean,
    /** 내용을 읽지 못했는지([SavedItem.isContentUnreadable]). 링크는 [linkOnly] 와 같다. */
    val contentUnreadable: Boolean,
    val reclassify: ItemReclassifyState,
    val reclassifyResult: LastReclassifyResult?,
) {
    companion object {
        /**
         * [reclassify] 는 재분류 진행 상태([ReclassifyProgress]), [lastClassifiedAt] 은 마지막 분류가 끝난 시각
         * ([ReclassifyTimeLimit.lastClassifiedAt]), [reclassifyLimitReached] 는 오늘 재분류를 다 썼는지다.
         * [retryFailedToday] 는 정리 한도로 실패한 날이 오늘인지, [retryLimitReached] 는 오늘 다시 정리를 다 썼는지,
         * [retryInProgress] 는 카테고리가 있는 정리 실패 저장물을 다시 정리하는 중인지다([ItemRetryState.of], [RetryProgress]).
         * [imageUrl] 은 이미지 저장물의 이미지를 여는 주소다. 링크면 null 이다. [thumbnailUrl] 은 복사해 둔 썸네일을 여는 주소다.
         */
        fun of(
            item: SavedItem,
            domains: RegistrableDomains,
            reclassify: ReclassifyProgress,
            lastClassifiedAt: Instant?,
            reclassifyLimitReached: Boolean,
            retryFailedToday: Boolean,
            retryLimitReached: Boolean,
            retryInProgress: Boolean,
            imageUrl: String? = null,
            thumbnailUrl: String? = null,
        ): ItemDetail {
            val failReason = item.failReason()
            return ItemDetail(
                itemId = checkNotNull(item.id) { "저장한 저장물만 상세를 만든다" },
                itemType = item.itemType,
                title = item.displayTitle,
                summary = item.summary,
                thumbnailUrl = imageUrl ?: thumbnailUrl ?: item.ogImageUrl,
                platform = item.platform,
                platformName = item.originalUrl?.let { LinkSites.platformName(it, domains) },
                savedAt = item.createdAt,
                originalUrl = OriginalUrl.of(item, imageUrl),
                confirmed = item.confirmedAt != null,
                bookmarked = item.bookmarkedAt != null,
                memo = item.memo,
                // 자동 분류 오류는 기타다(PRD PROCESS-02). 요청하고 5분이 지나 오류가 됐는데 워커가 아직 기타로 저장하지 않았으면 여기서 맞춘다.
                category = if (reclassify.result == LastReclassifyResult.ERROR) Category.ETC else item.category,
                processStatus = item.processStatus,
                failReason = failReason,
                retry = ItemRetryState.of(failReason, retryFailedToday, retryLimitReached, retryInProgress),
                linkOnly = isLinkOnly(item.processStatus, item.collectLevel),
                contentUnreadable = item.isContentUnreadable(),
                reclassify = ItemReclassifyState.of(
                    item,
                    reclassify.inProgress,
                    lastClassifiedAt,
                    reclassifyLimitReached,
                ),
                reclassifyResult = reclassify.result,
            )
        }
    }
}
