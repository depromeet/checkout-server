package com.depromeet.checkout.core.image

import com.depromeet.checkout.core.common.error.ErrorCategory
import com.depromeet.checkout.core.common.error.ErrorCode

/** 올린 이미지를 받을 수 없는 이유와 이미지 저장소에서 온 오류. */
enum class ImageError(override val message: String, override val category: ErrorCategory) : ErrorCode {
    /** 받지 않는 형식이다. 확장자가 아니라 파일 내용으로 본다([ImageUpload]). */
    IMAGE_UNSUPPORTED_TYPE("담을 수 없는 형식의 이미지입니다.", ErrorCategory.BAD_REQUEST),

    /** 파일 크기나 가로 · 세로가 기준을 넘는다([ImageUpload]). */
    IMAGE_TOO_LARGE("이미지가 너무 큽니다.", ErrorCategory.BAD_REQUEST),

    /** 저장소의 호출 한도에 걸렸거나, 동시에 올리는 이미지가 많아 차례를 얻지 못했다([ImageUploadMemory]). */
    IMAGE_RATE_LIMITED("요청이 많아 이미지를 잠시 처리할 수 없습니다. 잠시 후 다시 시도해 주세요.", ErrorCategory.UPSTREAM_RATE_LIMITED),

    /** 그 밖에 저장소를 쓰지 못했다(오류 응답, 시간 초과, 연결 실패, 권한 설정 오류). */
    IMAGE_UNAVAILABLE("이미지를 처리할 수 없습니다. 잠시 후 다시 시도해 주세요.", ErrorCategory.SERVICE_UNAVAILABLE),
}
