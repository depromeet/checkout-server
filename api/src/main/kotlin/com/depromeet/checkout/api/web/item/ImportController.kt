package com.depromeet.checkout.api.web.item

import com.depromeet.checkout.api.web.common.ApiResponse
import com.depromeet.checkout.api.web.common.CurrentMemberId
import com.depromeet.checkout.api.web.common.FromShareSheet
import com.depromeet.checkout.core.item.ImportFilter
import com.depromeet.checkout.core.item.ItemService
import com.depromeet.checkout.core.item.SaveRoute
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import io.swagger.v3.oas.annotations.responses.ApiResponse as SwaggerResponse

/**
 * 가져오기 API (spec `be/api-import.md` I-1 ~ I-9).
 */
@Tag(name = "가져오기", description = "링크 저장, 이미 담은 링크 확인, 한 번에 담기, 정리 상태 목록 · 확인, 다시 정리, 남은 한도")
@RestController
@RequestMapping("/api/v1")
class ImportController(private val itemService: ItemService) {
    @Operation(
        summary = "I-1 링크 저장",
        description =
        "새로 저장하면 201, 이미 저장한 링크면 200 alreadySaved 다(저장 개수에 세지 않는다). 지운 저장물의 링크면 새로 저장한다(201). " +
            "판정 순서: 동의 철회(403) → 입력값(400) → 이미 저장한 링크(200) → 일주일 한도(429) → 저장(201). " +
            "403 AUTH_TERMS_AGREEMENT_REQUIRED, 400 ITEM_INVALID_URL · ITEM_URL_TOO_LONG · ITEM_MEMO_TOO_LONG, " +
            "429 ITEM_SAVE_LIMIT_EXCEEDED.",
    )
    @ApiResponses(
        SwaggerResponse(responseCode = "201", description = "새로 저장함. item 은 정리 전(PENDING) 카드"),
        SwaggerResponse(responseCode = "200", description = "이미 저장한 링크. item 은 기존 저장물의 카드"),
    )
    @PostMapping("/items")
    fun save(
        @Parameter(hidden = true) @CurrentMemberId memberId: Long,
        @Parameter(hidden = true) @FromShareSheet fromShareSheet: Boolean,
        @RequestBody request: ItemSaveRequest,
    ): ResponseEntity<ApiResponse<ItemSaveResponse>> {
        val saveRoute = if (fromShareSheet) SaveRoute.SHARE_SHEET else SaveRoute.DIRECT
        val result = itemService.save(memberId, request.url, request.memo, saveRoute)
        val status = if (result.alreadySaved) HttpStatus.OK else HttpStatus.CREATED
        return ResponseEntity.status(status).body(ApiResponse(ItemSaveResponse.from(result)))
    }

    @Operation(
        summary = "I-2 정리 상태 목록",
        description =
        "지운 저장물은 빠진다. 최근 저장순. " +
            "카테고리가 생기면(AI 분류, 메모 자동 분류, 직접 고르기) 두 목록에서 모두 빠진다. " +
            "카테고리를 정하지 못한 저장물은 기타로 저장하므로 정리가 끝나거나 실패하면 두 목록에서 빠지고, 미분류는 새로 생기지 않는다. " +
            "counts 는 두 목록의 개수이고 첫 페이지에만 준다. " +
            "가져오기 탭을 보는 동안 바뀐 카드는 I-5 로 받는다. 동의를 철회해도 부를 수 있다. " +
            "400 INVALID_INPUT(잘못된 filter · cursor · size).",
    )
    @GetMapping("/import/items")
    fun list(
        @Parameter(hidden = true) @CurrentMemberId memberId: Long,
        @Parameter(description = "ALL 전체(기본), UNCLASSIFIED 미분류(카테고리를 정하지 못하면 기타라 새로 들어가는 것이 없다)")
        @RequestParam(defaultValue = "ALL") filter: ImportFilter,
        @Parameter(description = "앞 응답의 nextCursor. 없으면 처음부터")
        @RequestParam(required = false) cursor: String?,
        @Parameter(description = "1~50") @RequestParam(defaultValue = "20") size: Int,
    ): ApiResponse<ImportCardPageResponse> =
        ApiResponse(ImportCardPageResponse.from(itemService.importList(memberId, filter, cursor, size)))

    @Operation(
        summary = "I-3 다시 정리하기",
        description =
        "요청 본문은 없다. 정리 실패 저장물을 처음부터 다시 정리한다. " +
            "다만 벡터 만들기만 실패했으면 벡터만 다시 만든다(AI 가 고른 기타는 카테고리를 다시 찾으려고 처음부터 한다). " +
            "직접 고른 카테고리와 메모는 바뀌지 않는다. " +
            "정리 실패 저장물은 카테고리가 있어(없던 것은 기타) FAILED 그대로 컬렉션에 남고 정리 상태 목록에는 보이지 않는다. " +
            "상세 retry 는 IN_PROGRESS 이고, 응답 카드 chip 은 FAILED 다. " +
            "내용 정리가 끝나면 AI 가 고른 기타만 새로 찾은 카테고리로 바뀌고, 기타가 아닌 카테고리는 그대로다. " +
            "그 뒤 채팅 검색 데이터를 만들다 실패하면 새 카테고리는 남고 FAILED 다. " +
            "받아들인 요청만 다시 정리 한도에 센다. 요청이 겹치면 하나만 받아들이고 나머지는 409 다. " +
            "403 AUTH_TERMS_AGREEMENT_REQUIRED, 404 ITEM_NOT_FOUND, " +
            "409 ITEM_RETRY_NOT_ALLOWED(정리 실패가 아님 · 카테고리가 있는 저장물을 이미 다시 정리하는 중 · 원문 접근 제한 · " +
            "정리 한도로 실패한 날), 429 ITEM_RETRY_LIMIT_EXCEEDED. " +
            "메모 자동 분류 중이면 그 분류를 끝내고 받는다. " +
            "409 와 429 에 함께 걸리면 409 다.",
    )
    @PostMapping("/items/{itemId}/retry")
    @ResponseStatus(HttpStatus.ACCEPTED)
    fun retry(
        @Parameter(hidden = true) @CurrentMemberId memberId: Long,
        @PathVariable itemId: Long,
    ): ApiResponse<ItemRetryResponse> = ApiResponse(ItemRetryResponse.from(itemService.retry(memberId, itemId)))

    @Operation(
        summary = "I-4 이번 주 남은 한도",
        description =
        "입력 영역 · 저장 시트를 열 때 부른다. save.used 가 save.limit 이면 링크 입력과 저장 버튼을 끄고, resetAt 이 지나면 다시 부른다. " +
            "save 는 링크 한도다. 이미지 한도는 saveByType.image 로 본다. " +
            "저장 한도(save · saveByType)는 매주 월요일 00:00(한국 시간)에, 다시 정리 · 메모 자동 분류 한도는 자정에 새로 센다.",
    )
    @GetMapping("/import/limits")
    fun limits(@Parameter(hidden = true) @CurrentMemberId memberId: Long): ApiResponse<ImportLimitsResponse> =
        ApiResponse(ImportLimitsResponse.from(itemService.limits(memberId)))

    @Operation(
        summary = "I-5 정리 상태 확인",
        description =
        "가져오기 탭과 컬렉션(현황 · 전체 · 미확인 목록)에서 정리 전 · 정리 중 카드와 reclassifying 이 참인 카드의 " +
            "ID 로 부른다. 가져오기 탭에서는 링크 저장 직후 10초 동안 1초마다, 그 뒤에는 5초마다, 컬렉션에서는 5초마다 부른다(PRD IMPORT-03 · INSIGHT-01). " +
            "저장물 카드의 정리 상태(processStatus · classifying · retrying)를 쓰는 새 컬렉션 화면은 이 API 대신 S-12 를 부른다. " +
            "아직 I-2 전체 목록에 있으면 items 에 카드로, 빠졌으면 completedItemIds 에 넣는다. 정리에 실패해 기타로 컬렉션에 들어간 것도 " +
            "completedItemIds 에 있다. 그 뒤의 메모 자동 분류는 여기에 나오지 않으므로 " +
            "끝났는지는 S-12 의 classifying 이나 상세(S-3)의 reclassify 로 본다. " +
            "같은 ID 는 한 번만 준다. " +
            "counts 는 지금 두 목록의 개수다(I-2 와 같음). " +
            "지운 저장물, 다른 회원의 저장물, 없는 ID 는 items · completedItemIds 어디에도 넣지 않고 404 를 주지 않는다. " +
            "동의를 철회해도 부를 수 있다. 400 INVALID_INPUT(잘못된 ids).",
    )
    @GetMapping("/import/items/status")
    fun status(
        @Parameter(hidden = true) @CurrentMemberId memberId: Long,
        @Parameter(description = "확인할 저장물 ID. 쉼표로 잇고 1~50개 (예: 41,42,43)")
        @RequestParam ids: List<Long>,
    ): ApiResponse<ImportStatusResponse> =
        ApiResponse(ImportStatusResponse.from(itemService.importStatus(memberId, ids)))

    @Operation(
        summary = "I-6 이미 담은 링크 확인",
        description =
        "파일에서 찾은 링크를 담기 전에 이미 담은 것과 겹치는 것을 가린다. 저장하지 않고 한도에 세지 않는다. " +
            "판정 순서: INVALID → ALREADY_SAVED → DUPLICATED → NEW. 이미 담은 링크가 두 번 있으면 둘 다 ALREADY_SAVED 다. " +
            "같은 링크로 보는 기준은 I-1 과 같다. 동의를 철회해도 부를 수 있다. " +
            "400 INVALID_INPUT(urls 가 1개보다 적거나 1,000개를 넘음. NUL 문자(U+0000)가 든 주소가 하나라도 있으면 그 링크만 INVALID 가 되지 않고 " +
            "요청 전체가 400 이라, 보내기 전에 뺀다).",
    )
    @PostMapping("/import/links/check")
    fun checkLinks(
        @Parameter(hidden = true) @CurrentMemberId memberId: Long,
        @RequestBody request: LinkCheckRequest,
    ): ApiResponse<LinkCheckResponse> =
        ApiResponse(LinkCheckResponse.from(itemService.checkLinks(memberId, request.urls.orEmpty())))

    @Operation(
        summary = "I-7 한 번에 담기",
        description =
        "모두 담거나 하나도 담지 않는다. 이미 담은 것과 요청 안에서 겹치는 것은 빼고 담는다. 정리는 50개씩 나눠 차례로 하고, 하나씩 담은 링크를 먼저 정리한다. " +
            "한 번에 담은 것이 일시적 오류로 실패하면 30분 뒤에 한 번 더 정리한다(그동안 PENDING, 다시 정리 한도에 세지 않는다). " +
            "판정 순서: 동의 철회(403) → 형식(400) → 같은 requestId(200) → 링크 · 이미지(400) → 모두 겹침(200, batch null) → " +
            "앞서 담은 것을 정리하는 중(409) → 일주일 한도(429) → 저장(201). " +
            "403 AUTH_TERMS_AGREEMENT_REQUIRED, 400 INVALID_INPUT · ITEM_INVALID_URL · ITEM_URL_TOO_LONG · " +
            "ITEM_IMAGE_NOT_FOUND(없음 · 다른 회원 것 · 24시간 지남 · 담은 뒤 지움), " +
            "409 ITEM_BATCH_IN_PROGRESS, 429 ITEM_SAVE_LIMIT_EXCEEDED.",
    )
    @ApiResponses(
        SwaggerResponse(responseCode = "201", description = "새로 담음"),
        SwaggerResponse(
            responseCode = "200",
            description = "같은 requestId 로 이미 담았거나(그때의 batch), 모두 겹쳐 담지 않음(batch null)",
        ),
    )
    @PostMapping("/import/batches")
    fun saveBatch(
        @Parameter(hidden = true) @CurrentMemberId memberId: Long,
        @RequestBody request: ImportBatchSaveRequest,
    ): ResponseEntity<ApiResponse<ImportBatchSaveResponse>> {
        val result = itemService.saveBatch(memberId, request.toCore())
        val status = if (result.created) HttpStatus.CREATED else HttpStatus.OK
        return ResponseEntity.status(status).body(ApiResponse(ImportBatchSaveResponse.from(result)))
    }

    @Operation(
        summary = "I-8 한 번에 담기 진행 상황",
        description = "가장 최근에 담은 것 하나를 준다. PROCESSING 이면 5초마다 다시 부른다. 동의를 철회한 동안에는 정리가 멈춰 있어 다시 부르지 않는다. " +
            "동의를 철회해도 부를 수 있다.",
    )
    @GetMapping("/import/batches/current")
    fun currentBatch(
        @Parameter(hidden = true) @CurrentMemberId memberId: Long,
    ): ApiResponse<CurrentImportBatchResponse> =
        ApiResponse(CurrentImportBatchResponse.from(itemService.currentBatch(memberId)))

    @Operation(
        summary = "I-9 한 번에 담기 확인",
        description = "완료 배너의 [결과 보기]를 누르면 부른다. 그 뒤 I-8 이 주지 않는다. 이미 확인했어도 204 다. 동의를 철회해도 부를 수 있다. " +
            "409 ITEM_BATCH_IN_PROGRESS(아직 PROCESSING), 404 ITEM_BATCH_NOT_FOUND(없거나 다른 회원의 것).",
    )
    @PostMapping("/import/batches/{batchId}/confirm")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun confirmBatch(@Parameter(hidden = true) @CurrentMemberId memberId: Long, @PathVariable batchId: Long): Unit =
        itemService.confirmBatch(memberId, batchId)
}
