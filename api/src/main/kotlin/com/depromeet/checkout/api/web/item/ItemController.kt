package com.depromeet.checkout.api.web.item

import com.depromeet.checkout.api.web.common.ApiResponse
import com.depromeet.checkout.api.web.common.CurrentMemberId
import com.depromeet.checkout.core.item.AttentionGroup
import com.depromeet.checkout.core.item.Category
import com.depromeet.checkout.core.item.ItemFilter
import com.depromeet.checkout.core.item.ItemListCondition
import com.depromeet.checkout.core.item.ItemService
import com.depromeet.checkout.core.item.ItemType
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

/**
 * 컬렉션 · 저장물 상세 API (spec `be/api-collection.md` S-1 ~ S-15).
 */
@Tag(
    name = "컬렉션",
    description = "현황 · 인사이트 · 목록 · 상세, 정리 상태 확인, 확인이 필요한 정보, 원문 열기, 북마크, 메모, 카테고리, 재분류, 삭제, 조회 기록. " +
        "컬렉션에는 정리 완료 저장물과 정리 실패 저장물(카테고리를 못 정했으면 기타)이 들어가고 지운 저장물은 빠진다. " +
        "현황 · 목록은 includeUnfinished 가 참이면 정리가 끝나지 않은 저장물도 함께 준다",
)
@RestController
@RequestMapping("/api/v1")
class ItemController(private val itemService: ItemService) {
    @Operation(
        summary = "S-1 현황 카드",
        description = "저장물이 0개면 개수는 모두 0, recent 는 [], lastSavedAt 은 null 이고 categories 는 모든 카테고리를 0개로 준다. " +
            "모든 값은 같은 시점에 읽는다. 정리 전 · 정리 중 저장물만 있어도 같고 정리 실패는 센다. 다만 inProgressCount 는 정리 전 · 정리 중이거나 " +
            "분류 중 · 다시 정리 중인 것을 센다. 자동으로 한 번 더 정리하기를 기다리는 것은 세지 않고, 정리를 시작하면 센다. " +
            "includeUnfinished 가 참이면 그 저장물도 개수와 recent 에 넣는다. 400 INVALID_INPUT(잘못된 includeUnfinished).",
    )
    @GetMapping("/items/summary")
    fun summary(
        @Parameter(hidden = true) @CurrentMemberId memberId: Long,
        @Parameter(description = INCLUDE_UNFINISHED_DESCRIPTION)
        @RequestParam(defaultValue = "false") includeUnfinished: Boolean,
    ): ApiResponse<ItemSummaryResponse> =
        ApiResponse(ItemSummaryResponse.from(itemService.summary(memberId, includeUnfinished)))

    @Operation(
        summary = "S-15 인사이트 한 줄",
        description = "부른 때부터 30일 전까지 저장한 것 중 가장 많이 담은 카테고리를 준다. 기타는 빼고, 개수가 같으면 S-8 순서에서 앞의 것이다. " +
            "3개 이상 담은 카테고리가 없으면 insight 가 null 이고 이때도 200 이다. " +
            "세는 기준은 includeUnfinished 를 보내지 않은 S-1 categories 와 같다. 동의를 철회해도 부를 수 있다.",
    )
    @GetMapping("/items/insight")
    fun insight(@Parameter(hidden = true) @CurrentMemberId memberId: Long): ApiResponse<ItemInsightResponse> =
        ApiResponse(ItemInsightResponse.from(itemService.insight(memberId)))

    @Operation(
        summary = "S-2 목록",
        description = "세 목록 모두 최근 저장순이다(북마크 목록도 저장한 시각 순). 확인되면 미확인만 보는 목록" +
            "(filter 가 UNCONFIRMED 이거나 confirmed 가 false)에서만 빠진다. " +
            "스크롤하는 사이에 저장 · 삭제 · 확인 · 북마크 해제가 있어도 같은 카드가 두 번 오거나 건너뛰지 않는다. " +
            "category · itemType · confirmed 는 filter · includeUnfinished 와 함께 쓸 수 있고, 모두 만족하는 것만 준다. " +
            "filter 가 앞 응답과 달라졌는지는 검사하지 않으니, filter 를 바꾸면 cursor 없이 처음부터 부른다. " +
            "400 INVALID_INPUT(잘못된 파라미터, 앞 응답과 다른 includeUnfinished · category · itemType · confirmed).",
    )
    @GetMapping("/items")
    fun list(
        @Parameter(hidden = true) @CurrentMemberId memberId: Long,
        @Parameter(description = "ALL 전체(기본), UNCONFIRMED 미확인, BOOKMARKED 북마크")
        @RequestParam(defaultValue = "ALL") filter: ItemFilter,
        @Parameter(description = "앞 응답의 nextCursor. 없으면 처음부터")
        @RequestParam(required = false) cursor: String?,
        @Parameter(description = "1~50") @RequestParam(defaultValue = "20") size: Int,
        @Parameter(description = INCLUDE_UNFINISHED_DESCRIPTION)
        @RequestParam(defaultValue = "false") includeUnfinished: Boolean,
        @Parameter(
            description = "카테고리 목록(S-8)의 code. 없으면 거르지 않는다. 다른 조건 없이 부르면 같은 includeUnfinished 로 부른 " +
                "현황(S-1) categories 의 개수가 센 저장물과 같다. " +
                "processStatus 가 PENDING · PROCESSING 인 저장물은 includeUnfinished 가 참이어도 주지 않는다",
        )
        @RequestParam(required = false) category: Category?,
        @Parameter(description = "LINK 링크만, IMAGE 이미지만. 없으면 둘 다")
        @RequestParam(required = false) itemType: ItemType?,
        @Parameter(description = "false 미확인만, true 확인한 것만. 없으면 거르지 않는다. 카드의 confirmed 와 같은 값이다")
        @RequestParam(required = false) confirmed: Boolean?,
    ): ApiResponse<ItemCardPageResponse> {
        val condition = ItemListCondition(includeUnfinished, category, itemType, confirmed)
        return ApiResponse(ItemCardPageResponse.from(itemService.list(memberId, filter, cursor, size, condition)))
    }

    @Operation(
        summary = "S-12 정리 상태 확인",
        description = "processStatus 가 PENDING · PROCESSING 이거나 classifying · retrying 이 참인 카드의 ID 로 5초마다 부른다. " +
            "정리가 끝난 저장물도 바뀐 카드로 준다. 같은 ID 는 한 번만 준다. 카드와 attentionCount 는 같은 시점에 읽는다. " +
            "지운 저장물, 다른 회원의 저장물, 없는 ID 는 빼고 404 를 주지 않는다. " +
            "동의를 철회한 동안에는 정리가 멈춰 상태가 바뀌지 않으므로 5초마다 부르지 않는다. 불러도 거절하지는 않는다. " +
            "400 INVALID_INPUT(ids 없음 · 0개 · 50개 초과 · 숫자가 아님).",
    )
    @GetMapping("/items/status")
    fun status(
        @Parameter(hidden = true) @CurrentMemberId memberId: Long,
        @Parameter(description = "확인할 저장물 ID. 쉼표로 잇고 1~50개 (예: 41,42,43)")
        @RequestParam ids: List<Long>,
    ): ApiResponse<ItemCardStatusResponse> =
        ApiResponse(ItemCardStatusResponse.from(itemService.cardStatus(memberId, ids)))

    @Operation(
        summary = "S-13 확인이 필요한 정보",
        description = "정리하지 못한 것(RETRY)과 메모가 필요한 것(MEMO)을 묶음마다 최근 저장순으로 준다. " +
            "메모가 있거나 카테고리를 직접 고른 저장물은 어느 묶음에도 없다. " +
            "다만 자동으로 기타가 된 저장물에 기타를 고르면 직접 고른 것으로 기억하지 않아 그대로 남는다. " +
            "원문 접근 제한으로 실패한 것과 PDF 처럼 내용을 받아 오지 않는 링크도 없다. " +
            "[다시 정리하기]를 누른 저장물은 정리하는 동안에도 RETRY 에 남고 retry 가 IN_PROGRESS 다. " +
            "group 이 앞 응답과 달라졌는지는 검사하지 않으니, group 을 바꾸면 cursor 없이 처음부터 부른다. " +
            "한 번에 담은 것이 자동으로 한 번 더 정리하기를 기다리는 동안에도 없다. " +
            "batchId 를 보내면 counts 도 그때 담은 것만 센다. " +
            "동의를 철회해도 부를 수 있다. 400 INVALID_INPUT(group 없음 · 잘못된 group · cursor · size), " +
            "404 ITEM_BATCH_NOT_FOUND(없거나 다른 회원의 batchId).",
    )
    @GetMapping("/items/attention")
    fun attention(
        @Parameter(hidden = true) @CurrentMemberId memberId: Long,
        @Parameter(description = "RETRY 정리하지 못한 것(일시적 오류 · 하루 한도 초과), MEMO 메모가 필요한 것(링크만 저장된 자료)")
        @RequestParam group: AttentionGroup,
        @Parameter(description = "앞 응답의 nextCursor. 없으면 처음부터")
        @RequestParam(required = false) cursor: String?,
        @Parameter(description = "1~50") @RequestParam(defaultValue = "20") size: Int,
        @Parameter(description = "그때 한 번에 담은 것(I-7)만 본다. 없으면 모두 본다")
        @RequestParam(required = false) batchId: Long?,
    ): ApiResponse<ItemAttentionPageResponse> =
        ApiResponse(ItemAttentionPageResponse.from(itemService.attention(memberId, group, cursor, size, batchId)))

    @Operation(
        summary = "S-14 모두 다시 정리",
        description = "요청 본문은 없다. S-13 의 RETRY 묶음에서 retry 가 AVAILABLE 인 것을 모두 다시 정리한다. 메모가 있는 정리 실패는 넣지 않는다. " +
            "몇 개든 다시 정리 하루 5회 중 한 번으로 센다. 다시 정리할 것이 없으면 acceptedCount 가 0 이고 세지 않는다. " +
            "정리는 50개씩 나눠 차례로 하고 진행 상황은 S-12 로 본다. " +
            "403 AUTH_TERMS_AGREEMENT_REQUIRED, 429 ITEM_RETRY_LIMIT_EXCEEDED(다시 정리할 것이 있는데 오늘 5번을 이미 씀).",
    )
    @PostMapping("/items/retry-all")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun retryAll(@Parameter(hidden = true) @CurrentMemberId memberId: Long): ApiResponse<ItemRetryAllResponse> =
        ApiResponse(ItemRetryAllResponse.from(itemService.retryAll(memberId)))

    @Operation(
        summary = "S-3 저장물 상세",
        description = "정리 상태와 관계없이 준다. 조회 기록을 남기지 않는다. 몇 번을 불러도 된다(조회 기록은 S-11). " +
            "404 ITEM_NOT_FOUND(없는 저장물, 다른 회원의 저장물, 지운 저장물).",
    )
    @GetMapping("/items/{itemId}")
    fun detail(
        @Parameter(hidden = true) @CurrentMemberId memberId: Long,
        @PathVariable itemId: Long,
    ): ApiResponse<ItemDetailResponse> = ApiResponse(ItemDetailResponse.from(itemService.detail(memberId, itemId)))

    @Operation(
        summary = "S-4 원문 열기 (확인)",
        description = "처음 열면 확인으로 바뀐다. 이미 확인이면 그대로 두고 204 다. 열 때마다 원문 열기 기록을 남긴다. " +
            "정리 상태와 관계없이, 동의를 철회해도 부를 수 있다. " +
            "400 INVALID_INPUT(entryPath 없음, messageId 가 숫자가 아님), 404 ITEM_NOT_FOUND.",
    )
    @PostMapping("/items/{itemId}/open")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun open(
        @Parameter(hidden = true) @CurrentMemberId memberId: Long,
        @PathVariable itemId: Long,
        @RequestBody request: ItemOpenRequest,
    ) = itemService.open(memberId, itemId, request.entryPath, request.messageId)

    @Operation(
        summary = "S-5 북마크 켜기",
        description = "이미 켜져 있어도 204 다. 정리 상태와 관계없이, 동의를 철회해도 부를 수 있다. 404 ITEM_NOT_FOUND.",
    )
    @PostMapping("/items/{itemId}/bookmark")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun bookmark(@Parameter(hidden = true) @CurrentMemberId memberId: Long, @PathVariable itemId: Long) =
        itemService.bookmark(memberId, itemId)

    @Operation(
        summary = "S-5 북마크 끄기",
        description = "이미 꺼져 있어도 204 다. 정리 상태와 관계없이, 동의를 철회해도 부를 수 있다. 404 ITEM_NOT_FOUND.",
    )
    @DeleteMapping("/items/{itemId}/bookmark")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun unbookmark(@Parameter(hidden = true) @CurrentMemberId memberId: Long, @PathVariable itemId: Long) =
        itemService.unbookmark(memberId, itemId)

    @Operation(
        summary = "S-6 메모 쓰기 · 고치기 · 지우기",
        description = "지금 메모와 같은 값이면 아무것도 바꾸지 않고 200 이다. 메모를 바꿔도 직접 고른 카테고리는 그대로다. " +
            "정리 실패 · 재분류 중에도 쓸 수 있다. 정리 실패 저장물에 메모를 쓰거나 고치면 실패 원인과 관계없이 메모로 카테고리를 고른다" +
            "(직접 고른 카테고리가 있거나 메모를 지우면 하지 않는다). 하루 재분류 횟수에 세지 않고, 분류 중에 다시 고치면 새 메모로 다시 고른다. " +
            "시작하고 5분 안에 끝나지 않거나, 1시간 안에 시작하지 못하거나, 실패하면 기타다. " +
            "정리 실패 저장물은 분류하기 전에도 컬렉션에 있다. 400 INVALID_INPUT(memo 키 없음) · ITEM_MEMO_TOO_LONG, " +
            "403 AUTH_TERMS_AGREEMENT_REQUIRED, 404 ITEM_NOT_FOUND, 409 ITEM_MEMO_NOT_EDITABLE(정리 전 · 정리 중).",
    )
    @PostMapping("/items/{itemId}/memo")
    fun memo(
        @Parameter(hidden = true) @CurrentMemberId memberId: Long,
        @PathVariable itemId: Long,
        @RequestBody request: ItemMemoRequest,
    ): ApiResponse<ItemMemoResponse> =
        ApiResponse(ItemMemoResponse(itemService.writeMemo(memberId, itemId, request.memo)))

    @Operation(
        summary = "S-7 카테고리 직접 고르기",
        description = "정리 완료 · 정리 실패 저장물만 고를 수 있다. 재분류 중에 고르면 고른 값을 따르고 재분류 결과는 버린다. " +
            "고르면 재분류 버튼이 사라진다. 지금 카테고리와 같은 값이면 그대로 200 이다. " +
            "400 INVALID_INPUT(없는 카테고리), 403 AUTH_TERMS_AGREEMENT_REQUIRED, 404 ITEM_NOT_FOUND, " +
            "409 ITEM_CATEGORY_NOT_EDITABLE(정리 전 · 정리 중).",
    )
    @PostMapping("/items/{itemId}/category")
    fun category(
        @Parameter(hidden = true) @CurrentMemberId memberId: Long,
        @PathVariable itemId: Long,
        @RequestBody request: ItemCategoryRequest,
    ): ApiResponse<ItemCategoryResponse> = ApiResponse(
        ItemCategoryResponse(CategoryResponse.from(itemService.chooseCategory(memberId, itemId, request.category))),
    )

    @Operation(
        summary = "S-8 카테고리 목록",
        description = "고정 8개를 이 순서로 보여 준다. 구성과 이름은 PRD PROCESS-02 를 따른다.",
    )
    @GetMapping("/categories")
    fun categories(): ApiResponse<CategoryListResponse> =
        ApiResponse(CategoryListResponse(itemService.categories().map(CategoryResponse::from)))

    @Operation(
        summary = "S-9 재분류 요청",
        description = "요청 본문은 없다. 정리가 끝난 미분류('링크만' 포함)이거나 AI 가 기타로 분류한 저장물의 카테고리를 AI 가 다시 고른다. " +
            "마지막 분류(처음 정리 · 다시 정리 · 재분류 · 메모 자동 분류가 끝난 때) 뒤에 메모를 쓰거나 고친 저장물만 받는다. 메모를 지운 것은 고친 것이 아니다. " +
            "재분류 중에도 processStatus 는 DONE 이다. 못 찾으면 category 는 그대로 null 이다. " +
            "받아들인 요청을 하루 5번까지 센다(찾았는지와 관계없다). 403 AUTH_TERMS_AGREEMENT_REQUIRED, 404 ITEM_NOT_FOUND, " +
            "409 ITEM_RECLASSIFY_NOT_ALLOWED(정리 전 · 정리 중, 정리 실패, 직접 고른 카테고리나 기타가 아닌 카테고리가 있음, " +
            "마지막 분류 뒤에 메모를 쓰거나 고치지 않음, 이미 재분류 중), " +
            "429 ITEM_RECLASSIFY_LIMIT_EXCEEDED.",
    )
    @PostMapping("/items/{itemId}/reclassify")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun reclassify(
        @Parameter(hidden = true) @CurrentMemberId memberId: Long,
        @PathVariable itemId: Long,
    ): ApiResponse<ItemReclassifyResponse> =
        ApiResponse(ItemReclassifyResponse.from(itemService.reclassify(memberId, itemId)))

    @Operation(
        summary = "S-10 저장물 삭제",
        description = "지우면 목록 · 현황 개수 · 가져오기 목록에서 빠지고, 다음 질문부터 채팅에서 찾지 않는다. " +
            "이미 받은 답변의 관련 저장물은 deleted 로 보인다. 정리 중이어도 지울 수 있고 정리는 멈춘다. 이번 주 저장 개수는 그대로다. 이미 지운 내 저장물을 다시 지우면 204 다. " +
            "이미지와 복사해 둔 썸네일 파일도 바로 지운다. 동의를 철회해도 부를 수 있다. 404 ITEM_NOT_FOUND(없는 저장물, 다른 회원의 저장물).",
    )
    @DeleteMapping("/items/{itemId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun delete(@Parameter(hidden = true) @CurrentMemberId memberId: Long, @PathVariable itemId: Long): Unit =
        itemService.delete(memberId, itemId)

    @Operation(
        summary = "S-11 조회 기록",
        description = "부를 때마다 조회 기록을 남긴다. 웹은 상세에 들어올 때 한 번만 보낸다. 이미지면 확인으로 바뀐다(링크는 S-4). " +
            "정리 상태와 관계없이, 동의를 철회해도 부를 수 있다. 400 INVALID_INPUT(entryPath 없음, messageId 가 숫자가 아님), " +
            "404 ITEM_NOT_FOUND.",
    )
    @PostMapping("/items/{itemId}/view")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun view(
        @Parameter(hidden = true) @CurrentMemberId memberId: Long,
        @PathVariable itemId: Long,
        @RequestBody request: ItemViewRequest,
    ) = itemService.view(memberId, itemId, request.entryPath, request.messageId)
}
