package com.depromeet.checkout.core.image

/** 저장할 이미지. [contentType] 은 화면이 열 때 그대로 응답 형식이 된다. */
class ImageFile(val content: ByteArray, val contentType: String) {
    init {
        require(content.isNotEmpty()) { "빈 이미지는 저장할 수 없다" }
        require(contentType in CONTENT_TYPES) { "저장할 수 있는 이미지 형식이 아니다" }
    }

    private companion object {
        /** SVG 는 스크립트를 담을 수 있어 넣지 않는다. */
        val CONTENT_TYPES = setOf("image/png", "image/jpeg", "image/webp", "image/gif")
    }
}
