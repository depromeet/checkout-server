package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.link.LinkSites
import com.depromeet.checkout.core.link.Platform
import com.depromeet.checkout.core.link.RegistrableDomains
import java.time.Instant

// 가져오기 화면(spec `be/api-import.md` 2절)이 그리는 값. 정리 상태 목록(E3-7)도 같은 변환을 쓴다.

/** 정리 상태 칩. 정리가 끝났으면 칩이 없다(null). */
enum class ImportChip {
    PENDING,
    PROCESSING,
    FAILED,
    ;

    companion object {
        /**
         * 재분류 중이면 처리 상태가 정리 완료여도 [PROCESSING] 이다(spec `be/api-import.md` 2절 `chip`).
         * 외부 AI 로 보낼 수 없는 회원([isAiTransferAllowed] 가 거짓)의 정리 중은 [PENDING] 이다. 정리가 멈춰 있기 때문이다(PRD COMMON-03).
         */
        fun of(status: ProcessStatus, reclassifying: Boolean, isAiTransferAllowed: Boolean): ImportChip? =
            when (status) {
                ProcessStatus.PENDING -> PENDING
                ProcessStatus.PROCESSING -> if (isAiTransferAllowed) PROCESSING else PENDING
                ProcessStatus.FAILED -> FAILED
                ProcessStatus.DONE -> if (reclassifying) PROCESSING else null
            }
    }
}

/** 정리 상태 카드 (`ImportCard`). */
data class ImportCard(
    val itemId: Long,
    val itemType: ItemType,
    val originalUrl: String,
    val title: String?,
    val platform: Platform,
    val platformName: String?,
    val chip: ImportChip?,
    /** [chip] 이 FAILED 일 때만. */
    val failReason: ItemFailReason?,
    val retryable: Boolean,
    val memoNeeded: Boolean,
    val reclassifying: Boolean,
    /**
     * `includeUnfinished` 를 보내지 않은 컬렉션 조회(S-1 · S-2)에 들어가 있는지. 옛 앱이 카테고리 없이 정리를 끝내 정리 상태 목록에 함께 보이는 저장물도 참이다.
     * 이미 저장한 링크(I-1)의 [보러 가기]가 상세와 가져오기 탭 정리 상태 목록 중 갈 곳을 이 값으로 고른다(PRD 4-1).
     */
    val inCollection: Boolean,
    /**
     * 정리 시작 시점("방금 전")의 기준. 저장 · 다시 정리 · 재분류를 요청한 시각과 멈춘 정리가 다시 이어진 시각 중 가장 최근이다
     * (spec `be/api-import.md` 2절).
     */
    val requestedAt: Instant,
    val savedAt: Instant,
) {
    companion object {
        /**
         * [reclassifyJobActive] 는 진행 중인 재분류 작업이 있는지, [lastRequestedAt] 은 정리를 마지막으로 요청했거나 이어 간 시각이다.
         * 정리 작업이 없으면 null 이고 저장한 시각을 쓴다. [retryFailedToday] · [retryLimitReached] 는 [ItemRetryState.of] 에 넘긴다.
         * [isAiTransferAllowed] 는 저장물 주인이 외부 AI 로 보낼 수 있는지다. 보낼 수 없으면 정리 중을 정리 전으로 보인다.
         * [retryInProgress] 는 카테고리가 있는 정리 실패 저장물을 다시 정리하는 중인지다([RetryProgress]). 그동안은 다시 정리할 수 없다.
         * [imageUrl] 은 이미지 저장물의 이미지를 여는 주소다. 링크면 null 이다.
         */
        fun of(
            item: SavedItem,
            domains: RegistrableDomains,
            reclassifyJobActive: Boolean,
            lastRequestedAt: Instant?,
            retryFailedToday: Boolean,
            retryLimitReached: Boolean,
            isAiTransferAllowed: Boolean,
            retryInProgress: Boolean,
            imageUrl: String? = null,
        ): ImportCard {
            // 재분류 중에 카테고리를 직접 고르면 작업이 남아 있어도 재분류 중이 아니다. S-3 `reclassify` 가 HIDDEN 인 것과 맞춘다.
            val reclassifying = reclassifyJobActive && item.isAutoClassifyTarget()
            val chip = ImportChip.of(item.processStatus, reclassifying, isAiTransferAllowed)
            val failReason = item.failCode.takeIf { chip == ImportChip.FAILED }
            return ImportCard(
                itemId = requireNotNull(item.id) { "저장한 저장물만 카드로 만든다" },
                itemType = item.itemType,
                originalUrl = item.originalUrl
                    ?: checkNotNull(imageUrl) { "이미지 저장물에는 이미지 주소가 있어야 한다" },
                title = item.displayTitle,
                platform = item.platform,
                platformName = item.originalUrl?.let { LinkSites.platformName(it, domains) },
                chip = chip,
                failReason = failReason,
                retryable = chip == ImportChip.FAILED &&
                    ItemRetryState.of(failReason, retryFailedToday, retryLimitReached, retryInProgress) ==
                    ItemRetryState.AVAILABLE,
                memoNeeded = isLinkOnly(item.processStatus, item.collectLevel) && item.memo == null,
                reclassifying = reclassifying,
                inCollection = item.isInCollection(),
                requestedAt = lastRequestedAt ?: item.createdAt,
                savedAt = item.createdAt,
            )
        }
    }
}

/** 한도 (`DailyLimit`). 다시 정리 · 재분류는 하루 한도, 링크 · 이미지 저장은 같은 모양의 일주일 한도다. */
data class ItemDailyLimit(val used: Int, val limit: Int, val resetAt: Instant)

/** 남은 한도(I-4). [save] 는 이번 주 링크, [saveImage] 는 이번 주 이미지 저장 한도이고 [retry] · [reclassify] 는 하루 한도다. */
data class ImportLimits(
    val save: ItemDailyLimit,
    val saveImage: ItemDailyLimit,
    val retry: ItemDailyLimit,
    val reclassify: ItemDailyLimit,
    /** 한 번에 담을 수 있는 이미지 수(I-7). 이미지 API 를 꺼 두었으면 0 이다. */
    val imageBatchMax: Int,
)

/** 링크 저장(I-1) 결과. */
data class ItemSaveResult(val alreadySaved: Boolean, val card: ImportCard, val saveLimit: ItemDailyLimit)

/** [ItemWriteService.save] 의 결과. 새로 저장했을 때만 발행할 작업이 있다. */
sealed interface ItemSaveOutcome {
    val item: SavedItem

    /** 이번 주에 저장한 링크 수. */
    val used: Int

    data class Saved(override val item: SavedItem, val jobId: Long, override val used: Int) : ItemSaveOutcome

    data class AlreadySaved(override val item: SavedItem, override val used: Int) : ItemSaveOutcome
}

/** 정리 상태 목록 두 개(I-2 `filter`)의 전체 개수. 지운 저장물은 세지 않는다. */
data class ImportCounts(val all: Long, val unclassified: Long)

/** 정리 상태 목록(I-2) 한 페이지. [counts] 는 첫 페이지에만 있다. [nextCursor] 가 null 이면 끝이다. */
data class ImportCardPage(val counts: ImportCounts?, val items: List<ImportCard>, val nextCursor: ItemCursor?)

/** 정리 상태 확인(I-5) 결과. */
data class ImportStatus(
    /** 지금 두 목록의 개수. I-2 의 [ImportCardPage.counts] 와 같은 기준이다. */
    val counts: ImportCounts,
    /** 아직 정리 상태 목록에 있는 저장물의 카드. 요청한 ID 순서다. */
    val items: List<ImportCard>,
    /** 카테고리가 정해져 정리 상태 목록에서 빠진 저장물(정리에 실패해 기타가 된 저장물 포함). 요청한 ID 순서다. */
    val completedItemIds: List<Long>,
)

/** 다시 정리(I-3) 결과. [card] 는 받아들인 저장물의 카드다. 카테고리가 없으면 정리 전, 있으면 정리 실패 카드다. */
data class ItemRetryResult(val card: ImportCard, val retryLimit: ItemDailyLimit)

/** [ItemWriteService.retry] 가 만든 다시 정리 작업과 이 요청까지 센 오늘 다시 정리 횟수. */
data class ItemRetryOutcome(val jobId: Long, val used: Int)

/** 모두 다시 정리(S-14) 결과. [acceptedCount] 는 이번에 다시 정리하기로 한 수다. */
data class ItemRetryAllResult(val acceptedCount: Int, val retryLimit: ItemDailyLimit)

/** [ItemWriteService.retryAll] 이 다시 정리하기로 한 수와, 이 요청까지 센 [countedAt] 날의 다시 정리 횟수. */
data class ItemRetryAllOutcome(val acceptedCount: Int, val used: Int, val countedAt: Instant)
