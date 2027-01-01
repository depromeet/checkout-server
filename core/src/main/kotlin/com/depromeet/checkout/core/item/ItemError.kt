package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.error.ErrorCategory
import com.depromeet.checkout.core.common.error.ErrorCode

/** 저장물 API(spec `be/api-import.md`, `be/api-collection.md`)의 에러 코드. */
enum class ItemError(override val message: String, override val category: ErrorCategory) : ErrorCode {
    /** 없는 저장물, 다른 회원의 저장물, 지운 저장물. 다른 회원의 저장물도 403 이 아니라 404 다. */
    ITEM_NOT_FOUND("저장한 정보를 찾을 수 없습니다.", ErrorCategory.NOT_FOUND),

    /** 저장 요청에서 링크를 찾을 수 없다(빈 값 포함). */
    ITEM_INVALID_URL("링크를 찾을 수 없습니다. 링크를 다시 확인해 주세요.", ErrorCategory.BAD_REQUEST),

    /** 뽑은 링크가 2,048자를 넘는다. */
    ITEM_URL_TOO_LONG("링크가 너무 깁니다.", ErrorCategory.BAD_REQUEST),

    /** 메모가 앞뒤 공백을 뺀 뒤 200자를 넘는다. */
    ITEM_MEMO_TOO_LONG("메모는 200자까지 쓸 수 있습니다.", ErrorCategory.BAD_REQUEST),

    /** 링크나 이미지의 일주일 한도를 다 썼다. 언제 다시 채워지는지는 화면이 I-4 의 `resetAt` 으로 알린다. */
    ITEM_SAVE_LIMIT_EXCEEDED("저장할 수 있는 개수를 모두 썼습니다.", ErrorCategory.TOO_MANY_REQUESTS),

    /** 담을 이미지가 없다. 다른 회원이 올렸거나, 올리고 24시간이 지났거나, 담은 뒤 지운 이미지도 같다. */
    ITEM_IMAGE_NOT_FOUND("이미지를 찾을 수 없습니다. 이미지를 다시 올려 주세요.", ErrorCategory.BAD_REQUEST),

    /** 앞서 한 번에 담은 것의 정리가 끝나지 않았다. 또 담거나(I-7) 결과를 확인할(I-9) 수 없다. */
    ITEM_BATCH_IN_PROGRESS("앞서 담은 정보를 정리하고 있습니다.", ErrorCategory.CONFLICT),

    /** 한 번에 담은 적이 없는 번호이거나 다른 회원의 것이다. */
    ITEM_BATCH_NOT_FOUND("한 번에 담은 기록을 찾을 수 없습니다.", ErrorCategory.NOT_FOUND),

    /** 정리 실패가 아니거나(정리 중 포함), 원문 접근 제한 실패, 정리 한도로 실패한 날과 같은 날. */
    ITEM_RETRY_NOT_ALLOWED("다시 정리할 수 없는 저장물입니다.", ErrorCategory.CONFLICT),
    ITEM_RETRY_LIMIT_EXCEEDED("오늘 다시 정리할 수 있는 횟수를 모두 썼습니다.", ErrorCategory.TOO_MANY_REQUESTS),

    /** 정리 전 · 정리 중에는 메모를 쓸 수 없다. */
    ITEM_MEMO_NOT_EDITABLE("정리가 끝난 뒤 메모를 쓸 수 있습니다.", ErrorCategory.CONFLICT),

    /** 정리 전 · 정리 중에는 카테고리를 고를 수 없다. */
    ITEM_CATEGORY_NOT_EDITABLE("정리가 끝난 뒤 카테고리를 고를 수 있습니다.", ErrorCategory.CONFLICT),

    /** 정리 전 · 정리 중, 정리 실패, 카테고리가 있음, 이미 재분류 중. */
    ITEM_RECLASSIFY_NOT_ALLOWED("재분류할 수 없는 저장물입니다.", ErrorCategory.CONFLICT),
    ITEM_RECLASSIFY_LIMIT_EXCEEDED("오늘 재분류할 수 있는 횟수를 모두 썼습니다.", ErrorCategory.TOO_MANY_REQUESTS),
}
