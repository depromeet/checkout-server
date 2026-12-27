package com.depromeet.checkout.api.web.item

import com.depromeet.checkout.api.web.common.ApiResponse
import com.depromeet.checkout.api.web.common.CurrentMemberId
import com.depromeet.checkout.core.item.ItemService
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestPart
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.multipart.MultipartFile
import io.swagger.v3.oas.annotations.responses.ApiResponse as SwaggerResponse

/**
 * 이미지 가져오기 API (spec `be/api-import.md` I-10 · I-11).
 * 이미지 저장물을 읽지 못하는 앱으로 되돌릴 수 있는 동안에는 끈다(docs/deployment.md `ITEM_IMAGE_ENABLED`).
 */
@Tag(name = "가져오기")
@RestController
@RequestMapping("/api/v1")
@ConditionalOnProperty("item.image.enabled", havingValue = "true")
class ImageImportController(private val itemService: ItemService) {
    @Operation(
        summary = "I-10 이미지 올리기",
        description =
        "담기 전에 이미지 파일 하나를 올린다. 저장물을 만들지 않고 저장 개수에 세지 않는다. 올린 뒤 24시간 안에 저장(I-11)하지 않으면 지운다. " +
            "JPG · PNG 만 받고 형식은 파일 내용으로 본다. 10MB 이하이고, 가로 · 세로 2,576px 이하이면서 " +
            "올림(가로/28) × 올림(세로/28)이 4,784 이하여야 한다. " +
            "세로가 가로의 3배를 넘으면 대신 가로 1,440px · 세로 8,000px 이하다. " +
            "서버는 줄이지 않으므로 줄여서 올린다. " +
            "같은 이미지인지는 줄이기 전 원본의 SHA-256(originalHash)으로 비교하고, 없으면 올린 파일로 비교한다. " +
            "403 AUTH_TERMS_AGREEMENT_REQUIRED, " +
            "400 IMAGE_UNSUPPORTED_TYPE · IMAGE_TOO_LARGE · INVALID_INPUT(file 없음, originalHash 형식이 틀림), " +
            "413 IMAGE_TOO_LARGE(요청 본문이 11MB 를 넘음), 503 IMAGE_RATE_LIMITED · IMAGE_UNAVAILABLE.",
    )
    @ApiResponses(
        SwaggerResponse(responseCode = "201", description = "올림. imageId 로 담는다(I-11)"),
        SwaggerResponse(responseCode = "200", description = "이미 담은 이미지. savedItemId 가 있다"),
    )
    @PostMapping("/import/images", consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    fun upload(
        @Parameter(hidden = true) @CurrentMemberId memberId: Long,
        @RequestPart file: MultipartFile,
        @Parameter(description = "줄이기 전 원본 파일의 SHA-256. 16진수 64자이고 대문자도 받는다")
        @RequestPart(required = false) originalHash: String?,
    ): ResponseEntity<ApiResponse<ImageUploadResponse>> {
        val response = ImageUploadResponse.from(
            itemService.uploadImage(memberId, file.size, originalHash, file::getBytes),
        )
        return ResponseEntity.status(response.alreadySaved.toStatus()).body(ApiResponse(response))
    }

    @Operation(
        summary = "I-11 이미지 한 장 담기",
        description =
        "올린 이미지(I-10)를 메모와 함께 저장물로 만든다. 같은 imageId 를 다시 보내거나 같은 이미지를 이미 담았으면 200 alreadySaved 다. " +
            "메모가 있으면 링크처럼 정리 전으로 시작하고, 없으면 바로 정리가 끝난다. " +
            "판정 순서: 동의 철회(403) → 입력값(400) → 이미 담은 이미지(200) → 일주일 한도(429) → 저장(201). " +
            "403 AUTH_TERMS_AGREEMENT_REQUIRED, 400 ITEM_MEMO_TOO_LONG · " +
            "ITEM_IMAGE_NOT_FOUND(없음 · 다른 회원 것 · 24시간 지남 · 담은 뒤 지움), 429 ITEM_SAVE_LIMIT_EXCEEDED.",
    )
    @ApiResponses(
        SwaggerResponse(responseCode = "201", description = "새로 담음"),
        SwaggerResponse(responseCode = "200", description = "이미 담은 이미지. item 은 기존 저장물의 카드"),
    )
    @PostMapping("/items/images")
    fun save(
        @Parameter(hidden = true) @CurrentMemberId memberId: Long,
        @RequestBody request: ImageSaveRequest,
    ): ResponseEntity<ApiResponse<ImageSaveResponse>> {
        val result = itemService.saveImage(memberId, request.imageId, request.memo)
        return ResponseEntity.status(result.alreadySaved.toStatus()).body(ApiResponse(ImageSaveResponse.from(result)))
    }

    private fun Boolean.toStatus() = if (this) HttpStatus.OK else HttpStatus.CREATED
}
