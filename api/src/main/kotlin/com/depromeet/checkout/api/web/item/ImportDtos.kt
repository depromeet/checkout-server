package com.depromeet.checkout.api.web.item

import com.depromeet.checkout.core.item.ImportBatchProgress
import com.depromeet.checkout.core.item.ImportBatchRequest
import com.depromeet.checkout.core.item.ImportBatchSaveResult
import com.depromeet.checkout.core.item.ImportBatchStatus
import com.depromeet.checkout.core.item.ImportCard
import com.depromeet.checkout.core.item.ImportCardPage
import com.depromeet.checkout.core.item.ImportChip
import com.depromeet.checkout.core.item.ImportCounts
import com.depromeet.checkout.core.item.ImportLimits
import com.depromeet.checkout.core.item.ImportSource
import com.depromeet.checkout.core.item.ImportStatus
import com.depromeet.checkout.core.item.ItemDailyLimit
import com.depromeet.checkout.core.item.ItemFailReason
import com.depromeet.checkout.core.item.ItemRetryResult
import com.depromeet.checkout.core.item.ItemSaveResult
import com.depromeet.checkout.core.item.ItemType
import com.depromeet.checkout.core.item.LinkCheckResult
import com.depromeet.checkout.core.item.LinkCheckStatus
import com.depromeet.checkout.core.link.Platform
import io.swagger.v3.oas.annotations.media.Schema
import tools.jackson.databind.annotation.JsonDeserialize
import java.time.Instant

// 가져오기 API(spec `be/api-import.md`)의 요청 · 응답 모양.

data class ItemSaveRequest(
    @Schema(
        description = "링크. 글이 섞여 있으면 http:// · https:// 링크 부분만 뽑고, 여러 개면 첫 번째를 쓴다. " +
            "유튜브 링크의 시작 시점(t, start)은 함께 저장한다",
        example = "이거 나중에 보기 https://youtu.be/abc123?t=90",
        requiredMode = Schema.RequiredMode.REQUIRED,
    )
    val url: String?,
    @Schema(
        description = "메모. 앞뒤 공백을 뺀 뒤 200자까지. 비었거나 공백만이면 메모 없음(null)으로 저장한다",
        example = "주말에 볼 것",
    )
    val memo: String?,
)

data class LinkCheckRequest(
    @Schema(
        description = "확인할 링크. 1~1,000개. 더 많으면 나눠 보낸다",
        example = "[\"https://youtu.be/abc123\", \"https://blog.naver.com/abc/223456\"]",
        requiredMode = Schema.RequiredMode.REQUIRED,
    )
    @param:JsonDeserialize(using = CappedStringsDeserializer::class)
    val urls: List<String?>?,
)

data class LinkCheckResponse(
    @Schema(description = "보낸 순서대로 링크마다 하나씩 있다")
    val results: List<LinkCheckResultResponse>,
) {
    companion object {
        fun from(results: List<LinkCheckResult>) = LinkCheckResponse(
            results.map { LinkCheckResultResponse(it.index, it.status, it.linkKey) },
        )
    }
}

data class LinkCheckResultResponse(
    @Schema(description = "요청 urls 에서의 자리. 0부터 센다")
    val index: Int,
    @Schema(
        description = "NEW 담을 수 있음, ALREADY_SAVED 이미 담은 링크, " +
            "DUPLICATED 아직 담지 않았고 요청 안에서 앞에 나온 링크와 같음, INVALID 링크로 볼 수 없거나 2,048자를 넘음",
    )
    val status: LinkCheckStatus,
    @Schema(
        description = "같은 링크끼리 같은 값. 나눠 보낸 요청에서도 같다. 같은지 비교하는 데만 쓴다. INVALID 면 null",
    )
    val linkKey: String?,
)

@Schema(description = "정리 상태 카드 (ImportCard)")
data class ImportCardResponse(
    val itemId: Long,
    @Schema(description = "LINK 링크, IMAGE 이미지")
    val itemType: ItemType,
    @Schema(description = "사용자가 넣은 링크. 글이 섞여 있었으면 뽑은 링크다. " + IMAGE_URL_DESCRIPTION)
    val originalUrl: String,
    @Schema(description = "정리 중에 먼저 채워질 수 있다. 지원하지 않는 링크는 사이트 이름이다. 없으면 null")
    val title: String?,
    @Schema(description = "정리하면서 바뀔 수 있다. 화면에 보이는 이름은 platformName 이다")
    val platform: Platform,
    @Schema(description = PLATFORM_NAME_DESCRIPTION)
    val platformName: String?,
    @Schema(
        description = "PENDING 정리 전, PROCESSING 정리 중(정리가 끝난 저장물을 메모로 분류하는 중 포함), FAILED 정리 실패, null 칩 없음. " +
            "동의를 철회한 회원의 정리 전 · 정리 중 저장물은 PENDING 이다",
    )
    val chip: ImportChip?,
    @Schema(description = "chip 이 FAILED 일 때만 있다. ACCESS_DENIED 는 옛 저장물에만 있고 새로 생기지 않는다(접근할 수 없는 링크는 정리 완료다)")
    val failReason: ItemFailReason?,
    @Schema(
        description = "참이면 [다시 정리]를 누를 수 있다. TEMPORARY 는 오늘 다시 정리 한도가 남았을 때, ACCESS_DENIED 는 항상 거짓, " +
            "DAILY_LIMIT 는 실패한 날이 지났고 오늘 다시 정리 한도가 남았을 때 참이다. " +
            "카테고리가 있는 정리 실패 저장물을 다시 정리하는 중이면 거짓이다. 그 밖에는 동의를 철회해도 그대로다",
    )
    val retryable: Boolean,
    @Schema(
        description = "정리 시작 시점(\"방금 전\", \"3분 전\")의 기준. 저장 · 다시 정리를 요청한 시각과 " +
            "멈춘 정리가 다시 이어진 시각 중 가장 최근이다",
    )
    val requestedAt: Instant,
    @Schema(description = "처음 저장한 시각")
    val savedAt: Instant,
    @Schema(
        description = "참이면 링크만 저장된 카드의 안내(\"링크만 저장된 자료예요. 메모를 입력해주세요.\")를 보여 준다. " +
            "S-3 linkOnly 가 참이고 메모가 없을 때다. 메모를 쓰면 거짓이 된다",
    )
    val memoNeeded: Boolean,
    @Schema(
        description = "참이면 메모로 분류 중이다. 정리가 끝난 저장물이면 chip 은 PROCESSING 이고 " +
            "처음 정리와는 이 값으로 나눈다. 정리 실패 저장물이면 chip 은 FAILED 그대로다. " +
            "S-3 reclassify 가 IN_PROGRESS 일 때와 같다. 분류 중 문구가 메모 안내보다 먼저다",
    )
    val reclassifying: Boolean,
    @Schema(
        description = "참이면 컬렉션(includeUnfinished 를 보내지 않은 S-1 · S-2)에 들어가 있다" +
            "(분류 중이라 chip 이 PROCESSING 이어도 같다). 이미 저장한 링크(I-1)의 [보러 가기]는 참이면 상세로, " +
            "거짓이면 가져오기 탭 정리 상태 목록(전체)으로 간다",
    )
    val inCollection: Boolean,
) {
    companion object {
        fun from(card: ImportCard) = ImportCardResponse(
            itemId = card.itemId,
            itemType = card.itemType,
            originalUrl = card.originalUrl,
            title = card.title,
            platform = card.platform,
            platformName = card.platformName,
            chip = card.chip,
            failReason = card.failReason,
            retryable = card.retryable,
            requestedAt = card.requestedAt,
            savedAt = card.savedAt,
            memoNeeded = card.memoNeeded,
            reclassifying = card.reclassifying,
            inCollection = card.inCollection,
        )
    }
}

@Schema(description = "한도 (DailyLimit). 채팅 하루 한도와 같은 모양이다. 저장 한도는 이번 주, 다시 정리 · 메모 자동 분류 한도는 오늘 기준이다")
data class ItemDailyLimitResponse(
    @Schema(description = "쓴 횟수")
    val used: Int,
    @Schema(description = "한도. 링크 저장은 일주일 500, 이미지 저장은 일주일 50, 다시 정리 · 메모 자동 분류는 하루 5")
    val limit: Int,
    @Schema(description = "다시 채워지는 시각. 저장 한도는 다음 월요일 00:00(한국 시간), 나머지는 다음 자정(한국 시간)이다")
    val resetAt: Instant,
) {
    companion object {
        fun from(limit: ItemDailyLimit) = ItemDailyLimitResponse(limit.used, limit.limit, limit.resetAt)
    }
}

data class ItemSaveResponse(
    @Schema(description = "참이면 이미 저장한 링크다(200). 새로 만들지 않고 기존 저장물의 메모도 바꾸지 않는다")
    val alreadySaved: Boolean,
    @Schema(description = "새로 저장했으면 새 카드, 이미 저장한 링크면 기존 저장물의 카드")
    val item: ImportCardResponse,
    @Schema(description = "이번 주 링크 저장 한도. 화면의 남은 개수를 고친다")
    val saveLimit: ItemDailyLimitResponse,
) {
    companion object {
        fun from(result: ItemSaveResult) = ItemSaveResponse(
            alreadySaved = result.alreadySaved,
            item = ImportCardResponse.from(result.card),
            saveLimit = ItemDailyLimitResponse.from(result.saveLimit),
        )
    }
}

data class ImportCountsResponse(
    @Schema(description = "전체 목록 개수", example = "7")
    val all: Long,
    @Schema(description = "미분류 목록 개수. 카테고리를 정하지 못하면 기타라 새로 늘지 않는다", example = "0")
    val unclassified: Long,
) {
    companion object {
        fun from(counts: ImportCounts) = ImportCountsResponse(all = counts.all, unclassified = counts.unclassified)
    }
}

data class ImportCardPageResponse(
    @Schema(description = "두 목록의 전체 개수. filter 와 상관없이 둘 다 준다. 첫 페이지(cursor 없이 부름)에만 주고, 이어 받는 페이지는 null 이다")
    val counts: ImportCountsResponse?,
    @Schema(description = "최근 저장순")
    val items: List<ImportCardResponse>,
    @Schema(description = "다음 페이지 커서. null 이면 끝이다. 웹은 해석하지 않고 그대로 돌려보낸다")
    val nextCursor: String?,
) {
    companion object {
        fun from(page: ImportCardPage) = ImportCardPageResponse(
            counts = page.counts?.let { ImportCountsResponse.from(it) },
            items = page.items.map { ImportCardResponse.from(it) },
            nextCursor = page.nextCursor?.encode(),
        )
    }
}

data class ItemRetryResponse(
    @Schema(description = "다시 정리를 받아들인 저장물의 카드. 정리 실패 그대로 컬렉션에 남아 chip 은 FAILED 다")
    val item: ImportCardResponse,
    @Schema(description = "다시 정리 한도")
    val retryLimit: ItemDailyLimitResponse,
) {
    companion object {
        fun from(result: ItemRetryResult) = ItemRetryResponse(
            item = ImportCardResponse.from(result.card),
            retryLimit = ItemDailyLimitResponse.from(result.retryLimit),
        )
    }
}

data class ImportLimitsResponse(
    @Schema(description = "이번 주 링크 저장 한도. saveByType.link 와 같다. 남은 개수는 limit - used 다")
    val save: ItemDailyLimitResponse,
    @Schema(description = "다시 정리 한도(하루 5번)")
    val retry: ItemDailyLimitResponse,
    @Schema(description = "메모 자동 분류 한도(하루 5번). used 는 오늘 메모를 써서 분류한 결과가 나온 횟수다")
    val reclassify: ItemDailyLimitResponse,
    @Schema(description = "링크 · 이미지의 이번 주 저장 한도. 서로의 한도를 줄이지 않는다")
    val saveByType: SaveLimitByTypeResponse,
    @Schema(description = "한 번에 담을 수 있는 이미지 수(I-7). 이미지 담기가 꺼져 있으면 0", example = "20")
    val imageBatchMax: Int,
) {
    companion object {
        fun from(limits: ImportLimits) = ImportLimitsResponse(
            save = ItemDailyLimitResponse.from(limits.save),
            retry = ItemDailyLimitResponse.from(limits.retry),
            reclassify = ItemDailyLimitResponse.from(limits.reclassify),
            saveByType = SaveLimitByTypeResponse(
                link = ItemDailyLimitResponse.from(limits.save),
                image = ItemDailyLimitResponse.from(limits.saveImage),
            ),
            imageBatchMax = limits.imageBatchMax,
        )
    }
}

data class SaveLimitByTypeResponse(val link: ItemDailyLimitResponse, val image: ItemDailyLimitResponse)

data class ImportStatusResponse(
    @Schema(description = "지금 두 목록의 전체 개수. I-2 의 counts 와 같다. 탭의 개수를 이 값으로 바꾼다")
    val counts: ImportCountsResponse,
    @Schema(description = "아직 정리 상태 목록에 있는 저장물의 카드")
    val items: List<ImportCardResponse>,
    @Schema(
        description = "카테고리가 정해져 목록에서 빠진 저장물(AI 분류, 메모 자동 분류, 직접 고르기, 정리에 실패해 기타가 된 것). " +
            "정리 실패도 들어 있어 이 값만으로 정리 완료로 보지 않는다",
    )
    val completedItemIds: List<Long>,
) {
    companion object {
        fun from(status: ImportStatus) = ImportStatusResponse(
            counts = ImportCountsResponse.from(status.counts),
            items = status.items.map { ImportCardResponse.from(it) },
            completedItemIds = status.completedItemIds,
        )
    }
}

/** 약관 동의(403)를 형식(400)보다 먼저 보려고 [type] 과 [source] 를 문자열로 받는다. */
data class ImportBatchSaveRequest(
    @Schema(
        description = "웹이 만드는 UUID. 응답을 받지 못해 다시 보낼 때 같은 값을 쓴다. 회원마다 따로 본다",
        example = "5f0c6a0e-6a53-4f43-9d5c-0b6a1f6f7c11",
        requiredMode = Schema.RequiredMode.REQUIRED,
    )
    val requestId: String?,
    @Schema(
        description = "담을 종류. LINK 면 links, IMAGE 면 imageIds 만 보낸다. 이미지 담기가 꺼져 있으면 IMAGE 는 400 이다",
        allowableValues = ["LINK", "IMAGE"],
        example = "LINK",
        requiredMode = Schema.RequiredMode.REQUIRED,
    )
    val type: String?,
    @Schema(description = "담을 링크. 화면에 보일 순서대로 보낸다. 1개부터 일주일 링크 한도(500개)까지")
    @param:JsonDeserialize(using = CappedBatchLinksDeserializer::class)
    val links: List<ImportBatchLinkRequest?>?,
    @Schema(description = "올린 이미지(I-10)의 imageId. type 이 IMAGE 일 때 화면에 보일 순서대로 보낸다. 최대 개수는 I-4 의 imageBatchMax 다")
    @param:JsonDeserialize(using = CappedStringsDeserializer::class)
    val imageIds: List<String?>?,
    @Schema(
        description = "링크를 가져온 곳. 지표에만 쓴다. 없거나 모르는 값이면 담기는 그대로 하고 기록만 비운다. type 이 IMAGE 면 무시한다",
        allowableValues = ["KAKAO_TALK", "NOTION", "BROWSER_BOOKMARK"],
        example = "KAKAO_TALK",
    )
    val source: String?,
) {
    fun toCore() = ImportBatchRequest(
        requestId = requestId,
        itemType = ItemType.entries.find { it.name == type },
        urls = links?.map { it?.url },
        imageIds = imageIds,
        source = ImportSource.entries.find { it.name == source },
    )
}

data class ImportBatchLinkRequest(
    @Schema(
        description = "링크. 읽는 법은 I-1 과 같다",
        example = "https://youtu.be/abc123",
        requiredMode = Schema.RequiredMode.REQUIRED,
    )
    val url: String?,
)

data class ImportBatchResponse(
    val batchId: Long,
    @Schema(description = "LINK 링크, IMAGE 이미지")
    val type: ItemType,
    @Schema(description = "PROCESSING 정리 중, DONE 모두 끝남. 자동으로 한 번 더 정리하는 것은 기다리지 않는다. 한 번 DONE 이면 바뀌지 않는다")
    val status: ImportBatchStatus,
    @Schema(description = "담은 개수. 이미 담은 것과 겹치는 것은 뺀 수다")
    val totalCount: Int,
    @Schema(description = "정리가 끝난 개수. 실패, 자동으로 한 번 더 정리하는 것, 정리 중에 지운 것도 센다. 줄어들지 않는다")
    val finishedCount: Int,
    @Schema(description = "지금 정리 실패인 개수. 자동으로 한 번 더 정리하는 것은 세지 않아 DONE 뒤에도 늘 수 있다")
    val failedCount: Int,
    @Schema(description = "이번에 담은 것 중 지금 확인이 필요한 정보(S-13) 수")
    val attentionCount: Int,
    @Schema(description = "담은 시각")
    val createdAt: Instant,
) {
    companion object {
        fun from(batch: ImportBatchProgress) = ImportBatchResponse(
            batchId = batch.batchId,
            type = batch.itemType,
            status = batch.status,
            totalCount = batch.totalCount,
            finishedCount = batch.finishedCount,
            failedCount = batch.failedCount,
            attentionCount = batch.attentionCount,
            createdAt = batch.createdAt,
        )
    }
}

data class ImportBatchSaveResponse(
    @Schema(description = "담은 것의 지금 진행 상황. 모두 겹쳐 담지 않았으면 null")
    val batch: ImportBatchResponse?,
    @Schema(description = "이미 담았거나 요청 안에서 겹쳐 뺀 수. 같은 requestId 로 다시 보내면 처음 요청 때의 값이다")
    val duplicateCount: Int,
    @Schema(description = "담은 종류의 이번 주 한도. 지금 값이다")
    val limit: ItemDailyLimitResponse,
) {
    companion object {
        fun from(result: ImportBatchSaveResult) = ImportBatchSaveResponse(
            batch = result.batch?.let { ImportBatchResponse.from(it) },
            duplicateCount = result.duplicateCount,
            limit = ItemDailyLimitResponse.from(result.limit),
        )
    }
}

data class CurrentImportBatchResponse(
    @Schema(description = "가장 최근에 담은 것. 담은 적이 없거나 결과를 확인했으면(I-9) null")
    val batch: ImportBatchResponse?,
) {
    companion object {
        fun from(batch: ImportBatchProgress?) = CurrentImportBatchResponse(batch?.let { ImportBatchResponse.from(it) })
    }
}
