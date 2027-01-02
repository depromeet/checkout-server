package com.depromeet.checkout.api.web.item

import com.depromeet.checkout.core.item.Category
import com.depromeet.checkout.core.item.ItemAttention
import com.depromeet.checkout.core.item.ItemAttentionCounts
import com.depromeet.checkout.core.item.ItemAttentionPage
import com.depromeet.checkout.core.item.ItemCard
import com.depromeet.checkout.core.item.ItemCardPage
import com.depromeet.checkout.core.item.ItemCardStatus
import com.depromeet.checkout.core.item.ItemCardType
import com.depromeet.checkout.core.item.ItemCategorySummary
import com.depromeet.checkout.core.item.ItemCollectionSummary
import com.depromeet.checkout.core.item.ItemDetail
import com.depromeet.checkout.core.item.ItemFailReason
import com.depromeet.checkout.core.item.ItemInsight
import com.depromeet.checkout.core.item.ItemListCounts
import com.depromeet.checkout.core.item.ItemReclassifyResult
import com.depromeet.checkout.core.item.ItemReclassifyState
import com.depromeet.checkout.core.item.ItemRetryAllResult
import com.depromeet.checkout.core.item.ItemRetryState
import com.depromeet.checkout.core.item.ItemType
import com.depromeet.checkout.core.item.LastReclassifyResult
import com.depromeet.checkout.core.item.ProcessStatus
import com.depromeet.checkout.core.link.Platform
import com.fasterxml.jackson.annotation.JsonProperty
import io.swagger.v3.oas.annotations.media.Schema
import java.time.Instant

// 컬렉션 · 저장물 상세 API(spec `be/api-collection.md`)의 요청 · 응답 모양과 조회 모델에서 바꾸는 함수.

@Schema(description = "저장물 카드 (ItemCard)")
data class ItemCardResponse(
    val itemId: Long,
    @Schema(description = "LINK 링크, IMAGE 이미지")
    val itemType: ItemType,
    @Schema(
        description = "A 제목 + 썸네일, B 제목만, C 제목 없음(링크만). 서버가 정한다. S-3 linkOnly 와는 기준이 다르다. " +
            "사이트 이름이 제목인 지원하지 않는 링크는 linkOnly 가 참이어도 B 다",
    )
    val cardType: ItemCardType,
    @Schema(description = "없으면 null")
    val title: String?,
    @Schema(description = "없으면 null(대체 이미지). 이미지와 인스타그램 게시물의 주소는 기한이 있어 저장해 두지 않는다")
    val thumbnailUrl: String?,
    @Schema(description = "화면에 보이는 이름은 platformName 이다")
    val platform: Platform,
    @Schema(description = PLATFORM_NAME_DESCRIPTION + ". C 유형 카드가 보여 준다")
    val platformName: String?,
    @Schema(
        description = "저장한 원문 주소. C 유형 카드에 메모도 platformName 도 없으면 이 값을 보여 준다. " +
            "유튜브 시작 시점은 붙이지 않는다. 원문은 상세(S-3)의 originalUrl 로 연다. " +
            IMAGE_URL_DESCRIPTION,
    )
    val originalUrl: String,
    @Schema(description = "저장한 시각")
    val savedAt: Instant,
    @Schema(description = "없으면 null. C 유형 카드가 보여 준다")
    val memo: String?,
    @Schema(description = "거짓이면 \"미확인\" 표시")
    val confirmed: Boolean,
    val bookmarked: Boolean,
    @Schema(
        description = "없으면 null(정리 전 · 정리 중, 정리가 끝난 미분류, 카테고리가 없는 정리 실패). " +
            "정리가 끝나기 직전에는 정리 중이어도 값이 있을 수 있어, 정리 중인지는 이 값이 아니라 processStatus 로 본다. " +
            "자동 분류가 오류로 끝나면(5분을 넘긴 것 포함) 기타다",
        types = ["object", "null"],
    )
    val category: CategoryResponse?,
    @Schema(description = "PENDING 정리 전, PROCESSING 정리 중, DONE 정리 완료, FAILED 정리 실패")
    val processStatus: ProcessStatus,
    @Schema(description = "참이면 카테고리를 자동으로 고르는 중이다. S-3 reclassify 가 IN_PROGRESS 일 때와 같다")
    val classifying: Boolean,
    @Schema(
        description = "참이면 카테고리가 있는 정리 실패 저장물을 다시 정리하는 중이다. 이때 processStatus 는 FAILED 그대로다. " +
            "S-3 retry 가 IN_PROGRESS 일 때와 같다",
    )
    val retrying: Boolean,
) {
    companion object {
        fun from(card: ItemCard) = ItemCardResponse(
            itemId = card.itemId,
            itemType = card.itemType,
            cardType = card.cardType,
            title = card.title,
            thumbnailUrl = card.thumbnailUrl,
            platform = card.platform,
            platformName = card.platformName,
            originalUrl = checkNotNull(card.originalUrl) { "원문 주소를 채운 카드만 응답으로 바꾼다" },
            savedAt = card.savedAt,
            memo = card.memo,
            confirmed = card.confirmed,
            bookmarked = card.bookmarked,
            category = card.category?.let(CategoryResponse::from),
            processStatus = card.processStatus,
            classifying = card.classifying,
            retrying = card.retrying,
        )
    }
}

data class ItemSummaryResponse(
    val unconfirmed: ItemUnconfirmedSummaryResponse,
    @Schema(description = "전체 개수. 0 이면 0개 화면을 그린다")
    val total: ItemCountResponse,
    val bookmarked: ItemCountResponse,
    @Schema(description = "최근 저장한 정보. 최근 저장순 최대 4개, 기간 조건 없음")
    val recent: List<ItemCardResponse>,
    @Schema(description = "S-8 의 모든 카테고리. 순서도 S-8 과 같고 0개인 것도 준다")
    val categories: List<ItemCategorySummaryResponse>,
    @Schema(
        description = "정리 중인 저장물 수. 카드의 processStatus 가 PENDING · PROCESSING 이거나 classifying · retrying 이 참인 것이다. " +
            "자동으로 한 번 더 정리하기를 기다리는 것은 processStatus 가 PENDING 이어도 세지 않고, 정리를 시작하면 센다. " +
            "여러 개에 해당해도 한 번만 세고, includeUnfinished 와 상관없이 같다",
    )
    val inProgressCount: Long,
    @Schema(description = ATTENTION_COUNT_DESCRIPTION + ". 0 이면 배너를 두지 않는다. includeUnfinished 와 상관없이 같다")
    val attentionCount: Long,
) {
    companion object {
        fun from(summary: ItemCollectionSummary) = ItemSummaryResponse(
            unconfirmed = ItemUnconfirmedSummaryResponse(
                count = summary.unconfirmedCount,
                lastSavedAt = summary.unconfirmedLastSavedAt,
                thumbnailUrl = summary.unconfirmedThumbnailUrl,
            ),
            total = ItemCountResponse(summary.totalCount),
            bookmarked = ItemCountResponse(summary.bookmarkedCount),
            recent = summary.recent.map(ItemCardResponse::from),
            categories = summary.categories.map(ItemCategorySummaryResponse::from),
            inProgressCount = summary.inProgressCount,
            attentionCount = summary.attentionCount,
        )
    }
}

data class ItemInsightResponse(
    @Schema(description = "최근 30일 동안 3개 이상 담은 카테고리가 없으면 null", types = ["object", "null"])
    val insight: InsightResponse?,
) {
    companion object {
        fun from(insight: ItemInsight?) = ItemInsightResponse(insight?.let(InsightResponse::from))
    }
}

data class InsightResponse(
    @Schema(description = "가장 많이 담은 카테고리. 기타는 나오지 않는다")
    val category: CategoryResponse,
    @Schema(description = "이 카테고리에 최근 30일 동안 담은 개수")
    val count: Long,
    @Schema(
        description = "count 에 센 저장물 중 썸네일이 있는 것을 최근 저장순으로 최대 3개. 없으면 []. " +
            "이미지와 인스타그램 게시물의 주소는 기한이 있어 저장해 두지 않는다",
    )
    val thumbnailUrls: List<String>,
) {
    companion object {
        fun from(insight: ItemInsight) = InsightResponse(
            category = CategoryResponse.from(insight.category),
            count = insight.count,
            thumbnailUrls = insight.thumbnailUrls,
        )
    }
}

data class ItemCategorySummaryResponse(
    val code: Category,
    @Schema(description = "화면에 보여 줄 이름", example = "맛집·장소")
    val name: String,
    @Schema(
        description = "이 카테고리의 저장물 수. processStatus 가 PENDING · PROCESSING 인 저장물은 세지 않는다. " +
            "카테고리가 있는 정리 실패는 세고, classifying · retrying 이 참인 동안에도 센다(inProgressCount 와 겹칠 수 있다). " +
            "카테고리가 없는 저장물은 어느 카테고리에도 세지 않는다",
    )
    val count: Long,
    @Schema(
        description = "썸네일이 있는 가장 최근 저장물의 썸네일. 그런 저장물이 없으면 null(대체 그래픽)",
        types = ["string", "null"],
    )
    val thumbnailUrl: String?,
) {
    companion object {
        fun from(summary: ItemCategorySummary) = ItemCategorySummaryResponse(
            code = summary.category,
            name = summary.category.displayName,
            count = summary.count,
            thumbnailUrl = summary.thumbnailUrl,
        )
    }
}

data class ItemUnconfirmedSummaryResponse(
    val count: Long,
    @Schema(description = "미확인 저장물 중 가장 최근에 저장한 시각. 미확인이 없으면 null")
    val lastSavedAt: Instant?,
    @Schema(
        description = "미확인 저장물 중 이미지이거나 썸네일이 있는 가장 최근 저장물의 썸네일. " +
            "그런 저장물이 없으면(미확인 0개 포함) null(대체 그래픽)",
        types = ["string", "null"],
    )
    val thumbnailUrl: String?,
)

data class ItemCountResponse(val count: Long)

@Schema(description = "목록의 탭과 \"미확인만 보기\"가 쓰는 개수. includeUnfinished 를 따른다")
data class ItemListCountsResponse(
    @Schema(description = "filter 와 category 를 만족하는 링크 수. itemType 과 confirmed 는 보지 않는다", example = "36")
    val link: Long,
    @Schema(description = "filter 와 category 를 만족하는 이미지 수. itemType 과 confirmed 는 보지 않는다", example = "12")
    val image: Long,
    @Schema(description = "filter 와 category 와 itemType 을 만족하는 미확인 수. confirmed 는 보지 않는다", example = "5")
    val unconfirmed: Long,
) {
    companion object {
        fun from(counts: ItemListCounts) = ItemListCountsResponse(counts.link, counts.image, counts.unconfirmed)
    }
}

data class ItemCardPageResponse(
    @Schema(
        description = "고른 조건을 모두 만족하는 전체 개수. 첫 페이지(cursor 없이 부름)에만 주고, 이어 받는 페이지는 null 이다",
    )
    val count: Long?,
    @Schema(
        description = "첫 페이지(cursor 없이 부름)에만 주고, 이어 받는 페이지는 null 이다",
        types = ["object", "null"],
    )
    val counts: ItemListCountsResponse?,
    @Schema(description = "최근 저장순")
    val items: List<ItemCardResponse>,
    @Schema(description = "다음 페이지 커서. null 이면 끝이다. 웹은 해석하지 않고 그대로 돌려보낸다")
    val nextCursor: String?,
) {
    companion object {
        fun from(page: ItemCardPage) = ItemCardPageResponse(
            count = page.count,
            counts = page.counts?.let(ItemListCountsResponse::from),
            items = page.items.map(ItemCardResponse::from),
            nextCursor = page.nextCursor?.encode(),
        )
    }
}

data class ItemCardStatusResponse(
    @Schema(description = "요청한 ids 순서. 정리가 끝난 저장물도 바뀐 카드로 준다")
    val items: List<ItemCardResponse>,
    @Schema(description = ATTENTION_COUNT_DESCRIPTION)
    val attentionCount: Long,
) {
    companion object {
        fun from(status: ItemCardStatus) = ItemCardStatusResponse(
            items = status.items.map(ItemCardResponse::from),
            attentionCount = status.attentionCount,
        )
    }
}

@Schema(description = "확인이 필요한 정보의 묶음마다의 개수. 둘을 더하면 현황(S-1)의 attentionCount 다")
data class ItemAttentionCountsResponse(
    @Schema(description = "정리하지 못한 것(RETRY)", example = "2")
    val retry: Long,
    @Schema(description = "메모가 필요한 것(MEMO)", example = "1")
    val memo: Long,
) {
    companion object {
        fun from(counts: ItemAttentionCounts) = ItemAttentionCountsResponse(counts.retry, counts.memo)
    }
}

@Schema(description = "확인이 필요한 정보 하나")
data class ItemAttentionResponse(
    val card: ItemCardResponse,
    @Schema(description = "상세(S-3) failReason 과 같은 값. MEMO 묶음에서는 null")
    val failReason: ItemFailReason?,
    @Schema(description = "[다시 정리하기] 버튼 상태. 상세(S-3) retry 와 같은 값. MEMO 묶음에서는 HIDDEN")
    val retry: ItemRetryState,
) {
    companion object {
        fun from(item: ItemAttention) =
            ItemAttentionResponse(ItemCardResponse.from(item.card), item.failReason, item.retry)
    }
}

data class ItemAttentionPageResponse(
    @Schema(
        description = "group 과 상관없이 둘 다 준다. 첫 페이지(cursor 없이 부름)에만 주고, 이어 받는 페이지는 null 이다",
        types = ["object", "null"],
    )
    val counts: ItemAttentionCountsResponse?,
    @Schema(description = "최근 저장순")
    val items: List<ItemAttentionResponse>,
    @Schema(description = "다음 페이지 커서. null 이면 끝이다. 웹은 해석하지 않고 그대로 돌려보낸다")
    val nextCursor: String?,
) {
    companion object {
        fun from(page: ItemAttentionPage) = ItemAttentionPageResponse(
            counts = page.counts?.let(ItemAttentionCountsResponse::from),
            items = page.items.map(ItemAttentionResponse::from),
            nextCursor = page.nextCursor?.encode(),
        )
    }
}

@Schema(description = "카테고리")
data class CategoryResponse(
    val code: Category,
    @Schema(description = "화면에 보여 줄 이름", example = "맛집·장소")
    val name: String,
) {
    companion object {
        fun from(category: Category) = CategoryResponse(code = category, name = category.displayName)
    }
}

data class ItemDetailResponse(
    val itemId: Long,
    @Schema(description = "LINK 링크, IMAGE 이미지")
    val itemType: ItemType,
    val title: String?,
    @Schema(description = "정리할 때 AI 가 만든 요약. 없으면 null(원문 내용을 읽지 못한 저장물 등)")
    val summary: String?,
    @Schema(description = "없으면 null(대체 이미지). 이미지와 인스타그램 게시물의 주소는 기한이 있어 저장해 두지 않는다")
    val thumbnailUrl: String?,
    val platform: Platform,
    @Schema(description = PLATFORM_NAME_DESCRIPTION)
    val platformName: String?,
    val savedAt: Instant,
    @Schema(
        description = "원문 보기로 여는 주소. 시작 시점이 있는 유튜브 영상이면 서버가 t=N(초)을 붙여서 준다. " +
            "주소에 이미 t 가 있으면 그대로 둔다. " + IMAGE_URL_DESCRIPTION,
    )
    val originalUrl: String,
    val confirmed: Boolean,
    val bookmarked: Boolean,
    val memo: String?,
    @Schema(description = "null 이면 \"미분류\"")
    val category: CategoryResponse?,
    @Schema(
        description = "PENDING 정리 전, PROCESSING 정리 중, DONE 정리 완료(재분류 중 포함), FAILED 정리 실패. " +
            "카테고리가 있는 정리 실패 저장물은 다시 정리하는 동안에도 FAILED 다. " +
            "동의를 철회한 동안 정리 중이던 저장물은 PENDING 이다",
    )
    val processStatus: ProcessStatus,
    @Schema(description = "정리 실패 원인. 정리 실패가 아니면 null")
    val failReason: ItemFailReason?,
    @Schema(
        description = "[다시 정리하기] 버튼 상태. IN_PROGRESS 는 카테고리가 있는 정리 실패 저장물을 다시 정리하는 중이다" +
            "(로딩, 비활성. 끝날 때까지 5초마다 다시 부른다). 동의를 철회하면 IN_PROGRESS 가 아니고, 그 밖의 값은 철회해도 그대로다",
    )
    val retry: ItemRetryState,
    @Schema(
        description = "참이면 \"링크만 담아둔 정보예요.\". 정리가 끝났고 원문을 읽지 않았거나 읽지 못해 링크만 남은 저장물이다" +
            "(지원하지 않는 링크, 유튜브 채널 · 재생목록, 인스타그램 프로필 · 스토리, 읽지 못했거나 글이 없는 인스타그램 게시물). 지원하지 않는 링크는 사이트 이름이 제목이라 B 카드다. " +
            "메모가 있어도 참이다. 정리 실패 저장물은 거짓이다",
    )
    val linkOnly: Boolean,
    @Schema(
        description = "참이면 내용을 읽지 못한 저장물이다. 링크는 linkOnly 와 같은 값이고 이미지는 거짓이다. 메모가 있어도 참이다. " +
            "정리 전 · 정리 중이거나 정리에 실패한 저장물은 거짓이다",
    )
    val contentUnreadable: Boolean,
    @Schema(
        description = "재분류 버튼 상태. IN_PROGRESS 분류 중(정리 실패면 메모 자동 분류 중), HIDDEN 없음, NOT_READY 정리 전 · 중, " +
            "MEMO_NOT_CHANGED 마지막 분류 뒤 메모를 고치지 않음(메모가 없을 때도), LIMIT_REACHED 오늘 5번을 다 씀, AVAILABLE 누를 수 있음. " +
            "동의를 철회해도 그대로다. 재분류 중에 철회하면 IN_PROGRESS 가 아니다",
    )
    val reclassify: ItemReclassifyState,
    @Schema(
        description = "마지막 자동 분류(재분류, 정리 실패 저장물의 메모 자동 분류) 결과. " +
            "ERROR 오류로 끝나 카테고리를 기타로 둠(작업 실패, 시간 안에 끝나지 않음. 재분류는 요청하고 5분, " +
            "메모 자동 분류는 시작하고 5분이고 1시간 안에 시작하지 못해도 같다), " +
            "NOT_FOUND 분류할 재료가 없어 미분류로 끝남. " +
            "카테고리를 찾았거나, 직접 골랐거나, 자동 분류 중이거나, 자동 분류한 적이 없거나, 동의 철회로 결과 없이 끝났거나, " +
            "메모를 지워 재료 없이 끝났는데 카테고리가 이미 있거나, 자동 분류 뒤에 다시 정리를 요청했으면 null",
    )
    val reclassifyResult: LastReclassifyResult?,
) {
    companion object {
        fun from(detail: ItemDetail) = ItemDetailResponse(
            itemId = detail.itemId,
            itemType = detail.itemType,
            title = detail.title,
            summary = detail.summary,
            thumbnailUrl = detail.thumbnailUrl,
            platform = detail.platform,
            platformName = detail.platformName,
            savedAt = detail.savedAt,
            originalUrl = detail.originalUrl,
            confirmed = detail.confirmed,
            bookmarked = detail.bookmarked,
            memo = detail.memo,
            category = detail.category?.let(CategoryResponse::from),
            processStatus = detail.processStatus,
            failReason = detail.failReason,
            retry = detail.retry,
            linkOnly = detail.linkOnly,
            contentUnreadable = detail.contentUnreadable,
            reclassify = detail.reclassify,
            reclassifyResult = detail.reclassifyResult,
        )
    }
}

data class ItemOpenRequest(
    @Schema(
        description = "누른 곳. DETAIL 저장물 상세의 원문 보기, CHAT 채팅의 관련 저장물. 모르는 값이어도 확인은 하고 기록만 건너뛴다",
        example = "DETAIL",
        requiredMode = Schema.RequiredMode.REQUIRED,
    )
    val entryPath: String,
    @Schema(
        description = "관련 저장물을 누른 답변의 메시지 id(C-1 · C-3 의 답변 id). entryPath 가 CHAT 일 때 보낸다. " +
            "없거나 null 이어도 되고, DETAIL 이면 무시한다. 내 답변인지는 확인하지 않는다",
    )
    val messageId: Long? = null,
)

data class ItemMemoRequest(
    // null 은 지우기다. 키가 없는 요청과 나누려고 키를 필수로 둔다(없으면 400 INVALID_INPUT).
    @param:JsonProperty(required = true)
    @Schema(
        description = "새 메모. 앞뒤 공백을 뺀 뒤 200자까지. null, 빈 문자열, 공백만이면 지운다. 키가 없으면 400 INVALID_INPUT",
        example = "주말에 갈 곳",
        requiredMode = Schema.RequiredMode.REQUIRED,
        nullable = true,
    )
    val memo: String?,
)

data class ItemMemoResponse(
    @Schema(description = "저장된 메모. 앞뒤 공백을 뺀 값이고, 지웠으면 null")
    val memo: String?,
)

data class ItemCategoryRequest(
    @Schema(
        description = "S-8 의 code 중 하나. 미분류로 되돌릴 수는 없다",
        requiredMode = Schema.RequiredMode.REQUIRED,
    )
    val category: Category,
)

data class ItemCategoryResponse(val category: CategoryResponse)

data class CategoryListResponse(
    @Schema(description = "고정 8개. 이 순서로 보여 준다")
    val categories: List<CategoryResponse>,
)

data class ItemReclassifyResponse(
    @Schema(
        description = "요청을 받아들인 직후라 항상 IN_PROGRESS. 이 값이 아니게 될 때까지 S-3 을 5초마다 다시 부른다",
        allowableValues = ["IN_PROGRESS"],
    )
    val reclassify: ItemReclassifyState,
    @Schema(description = "재분류 한도(하루 5번). used 는 이 요청까지 센 값이다")
    val reclassifyLimit: ItemDailyLimitResponse,
) {
    companion object {
        fun from(result: ItemReclassifyResult) =
            ItemReclassifyResponse(result.reclassify, ItemDailyLimitResponse.from(result.limit))
    }
}

data class ItemViewRequest(
    @Schema(
        description = "들어온 곳. DASHBOARD 현황의 최근 담아둔 정보, COLLECTION 전체 목록, CATEGORY 카테고리별 목록, " +
            "BOOKMARK 북마크 목록, ATTENTION 확인이 필요한 정보 목록, DUPLICATE 이미 담은 것을 다시 담았을 때 안내의 [보러가기], " +
            "IMPORT_DETAIL 가져오기 탭, CHAT 채팅에서 연 이미지. 모르는 값이면 기록만 건너뛰고 204 다",
        example = "COLLECTION",
        requiredMode = Schema.RequiredMode.REQUIRED,
    )
    val entryPath: String,
    @Schema(description = "이미지를 연 답변의 메시지 id. entryPath 가 CHAT 일 때 보낸다. 없거나 null 이어도 된다")
    val messageId: Long? = null,
)

/** 현황(S-1)과 정리 상태 확인(S-12)이 같이 쓰는 attentionCount 설명. */
internal const val ATTENTION_COUNT_DESCRIPTION =
    "확인이 필요한 정보 수. 목록(S-13) 두 묶음의 개수를 더한 것이다"

/** 현황(S-1)과 목록(S-2)이 같이 쓰는 includeUnfinished 설명. */
internal const val INCLUDE_UNFINISHED_DESCRIPTION =
    "참이면 정리가 끝나지 않은(정리 전 · 정리 중 · 카테고리 없는 정리 실패) 저장물도 함께 준다. 기본은 거짓이다"

/** 정리 상태 카드, 저장물 카드, 상세가 같이 쓰는 platformName 설명. */
internal const val PLATFORM_NAME_DESCRIPTION =
    "화면에 보이는 플랫폼 이름(예: \"브런치\", \"인스타그램\", \"쿠팡\"). 서버가 주소의 도메인으로 정하고 원문에 접속하지 않는다. " +
        "서버의 표에 없는 도메인이면 등록 도메인의 이름 부분을 주고(예: blog.example.co.kr → \"example\") platform 은 OTHER 다. " +
        "표의 도메인을 흉내 낸 주소는 실제 주인의 이름이다(coupang.com.evil.xyz → \"evil\"). " +
        "이름 부분이 표의 사이트와 같은데 표에 없는 도메인은 접미사까지 준다(coupang.shop → \"coupang.shop\"). " +
        "IP 주소처럼 도메인이 없는 주소는 null 이다"

data class ItemRetryAllResponse(
    @Schema(description = "이번에 다시 정리하기로 한 개수. 이미 다시 정리하는 중인 것은 넣지 않는다")
    val acceptedCount: Int,
    @Schema(description = "다시 정리 한도")
    val retryLimit: ItemDailyLimitResponse,
) {
    companion object {
        fun from(result: ItemRetryAllResult) = ItemRetryAllResponse(
            acceptedCount = result.acceptedCount,
            retryLimit = ItemDailyLimitResponse.from(result.retryLimit),
        )
    }
}
