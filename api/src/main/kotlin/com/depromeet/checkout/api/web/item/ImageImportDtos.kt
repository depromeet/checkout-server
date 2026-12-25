package com.depromeet.checkout.api.web.item

import com.depromeet.checkout.core.item.ImageSaveResult
import com.depromeet.checkout.core.item.ImageUploadResult
import com.depromeet.checkout.core.item.ItemDailyLimit
import io.swagger.v3.oas.annotations.media.Schema
import java.time.Instant
import java.util.UUID

// 이미지 가져오기 API(spec `be/api-import.md` I-10 · I-11)의 요청 · 응답 모양.

internal const val IMAGE_URL_DESCRIPTION =
    "이미지 저장물이면 이미지를 여는 주소다. 받은 뒤 1시간은 열리고 최대 2시간이면 막히므로 저장해 두지 않는다"

data class ImageUploadResponse(
    @Schema(description = "담기(I-11)에 넣는 값. 이미 담은 이미지면 null")
    val imageId: UUID?,
    @Schema(description = "참이면 같은 이미지를 이미 담았다(200)")
    val alreadySaved: Boolean,
    @Schema(description = "이미 담은 이미지의 저장물. 아니면 null")
    val savedItemId: Long?,
) {
    companion object {
        fun from(result: ImageUploadResult) = when (result) {
            is ImageUploadResult.Uploaded -> ImageUploadResponse(result.imageId, alreadySaved = false, null)
            is ImageUploadResult.AlreadySaved -> ImageUploadResponse(null, alreadySaved = true, result.savedItemId)
        }
    }
}

data class ImageSaveRequest(
    @Schema(description = "I-10 에서 받은 imageId", requiredMode = Schema.RequiredMode.REQUIRED)
    val imageId: String?,
    @Schema(description = "메모. 앞뒤 공백을 뺀 뒤 200자까지. 비었거나 공백만이면 메모 없음(null)으로 저장한다")
    val memo: String?,
)

data class ImageSaveResponse(
    @Schema(description = "참이면 이미 담은 이미지다(200). 새로 만들지 않고 기존 저장물의 메모도 바꾸지 않는다")
    val alreadySaved: Boolean,
    val item: ItemCardResponse,
    @Schema(description = "이미지 저장 한도")
    val imageLimit: ImageWeeklyLimitResponse,
) {
    companion object {
        fun from(result: ImageSaveResult) = ImageSaveResponse(
            alreadySaved = result.alreadySaved,
            item = ItemCardResponse.from(result.card),
            imageLimit = ImageWeeklyLimitResponse.from(result.limit),
        )
    }
}

@Schema(description = "일주일 한도")
data class ImageWeeklyLimitResponse(
    @Schema(description = "이번 주에 담은 이미지 수")
    val used: Int,
    val limit: Int,
    @Schema(description = "다시 채워지는 시각. 다음 월요일 00:00(한국 시간)이다")
    val resetAt: Instant,
) {
    companion object {
        fun from(limit: ItemDailyLimit) = ImageWeeklyLimitResponse(limit.used, limit.limit, limit.resetAt)
    }
}
