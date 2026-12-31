package com.depromeet.checkout.core.item

/** 이미 담은 링크 확인(I-6)의 링크 하나. 받은 주소는 담지 않고 요청에서의 자리([index])로 가리킨다. */
data class LinkCheckResult(
    val index: Int,
    val status: LinkCheckStatus,
    /** 같은 링크끼리 같은 값([SavedLink.normalizedUrlHash]). [LinkCheckStatus.INVALID] 면 null 이다. */
    val linkKey: String?,
)

/** 앞에 적은 것부터 본다. */
enum class LinkCheckStatus {
    /** 링크로 볼 수 없거나 너무 길다. */
    INVALID,

    /** 이미 담은 링크다. 요청에 여러 번 있으면 모두 이 값이다. */
    ALREADY_SAVED,

    /** 아직 담지 않았고 요청 안에서 앞에 나온 링크와 같다. */
    DUPLICATED,

    /** 담을 수 있다. */
    NEW,
}
