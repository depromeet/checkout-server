package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.common.error.CommonError
import com.depromeet.checkout.core.image.ImageKey
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * 회원이 올린 이미지(I-10). 담기(I-11) 전에는 저장물이 없다. 담으면 [SavedItem.imageId] 가 [id] 를 가리킨다.
 * 파일은 `ImageStorage` 에 있고, 여기에는 파일 이름([key])만 둔다.
 */
data class ItemImage(
    /** API 의 `imageId`. */
    val id: UUID,
    val memberId: Long,
    val key: ImageKey,
    /** 줄이기 전 원본의 SHA-256 (16진수 소문자 64자). 화면이 보내지 않았으면 올린 파일의 것이다. 같으면 같은 이미지다. */
    val contentHash: String,
    val createdAt: Instant,
) {
    /** 올린 뒤 담을 수 있는 시간이 지났는지. */
    fun isExpired(now: Instant): Boolean = !now.isBefore(createdAt.plus(KEEP_UNSAVED))

    companion object {
        /** 업로드만 하고 저장하지 않은 이미지를 두는 시간(spec `be/api-import.md` I-10). */
        val KEEP_UNSAVED: Duration = Duration.ofHours(24)

        /** 업로드만 하고 저장하지 않은 이미지의 파일을 지우기까지의 시간. 기한 직전에 저장하는 요청과 겹치지 않게 1시간 더 둔다. */
        val REMOVE_UNSAVED_AFTER: Duration = KEEP_UNSAVED.plusHours(1)

        /** 화면이 보낸 `imageId`. 우리가 준 모양이 아니면 null 이고, 부르는 쪽이 없는 이미지로 본다. */
        fun parseId(value: String?): UUID? = value?.let { runCatching { UUID.fromString(it) }.getOrNull() }

        private val HASH_PATTERN = Regex("[0-9a-f]{64}")

        /** 화면이 보낸 SHA-256 을 소문자로 맞춘다. 16진수 64자가 아니면 400 INVALID_INPUT. */
        fun checkHash(value: String): String = value.lowercase().takeIf(HASH_PATTERN::matches)
            ?: throw AppException(CommonError.INVALID_INPUT, "originalHash 형식이 아니다: length=${value.length}")
    }
}

/** 이미지 올리기(I-10) 결과. */
sealed interface ImageUploadResult {
    data class Uploaded(val imageId: UUID) : ImageUploadResult

    /** 같은 이미지를 이미 담았다. */
    data class AlreadySaved(val savedItemId: Long) : ImageUploadResult
}

/** 이미지 담기(I-11) 결과. [limit] 은 일주일 한도다. */
data class ImageSaveResult(val alreadySaved: Boolean, val card: ItemCard, val limit: ItemDailyLimit)

/** [ItemWriteService.saveImage] 의 결과. [used] 는 이번 주에 담은 이미지 수, [jobId] 는 발행할 처음 정리 작업(메모가 없으면 null)이다. */
data class ImageSaveOutcome(val item: SavedItem, val alreadySaved: Boolean, val used: Int, val jobId: Long? = null)
