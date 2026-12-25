package com.depromeet.checkout.core.image

import com.depromeet.checkout.core.common.error.ErrorCategory
import com.depromeet.checkout.core.common.error.ErrorCode

/** 이미지 저장소에서 온 오류. */
enum class ImageError(override val message: String, override val category: ErrorCategory) : ErrorCode {
    /** 저장소의 호출 한도에 걸렸다. */
    IMAGE_RATE_LIMITED("요청이 많아 이미지를 잠시 처리할 수 없습니다. 잠시 후 다시 시도해 주세요.", ErrorCategory.UPSTREAM_RATE_LIMITED),

    /** 그 밖에 저장소를 쓰지 못했다(오류 응답, 시간 초과, 연결 실패, 권한 설정 오류). */
    IMAGE_UNAVAILABLE("이미지를 처리할 수 없습니다. 잠시 후 다시 시도해 주세요.", ErrorCategory.SERVICE_UNAVAILABLE),
}
