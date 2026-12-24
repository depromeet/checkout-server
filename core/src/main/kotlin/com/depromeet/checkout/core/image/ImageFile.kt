package com.depromeet.checkout.core.image

/** 저장할 이미지. [contentType] 은 화면이 열 때 그대로 응답 형식이 된다. */
class ImageFile(val content: ByteArray, val contentType: String) {
    init {
        require(content.isNotEmpty()) { "빈 이미지는 저장할 수 없다" }
        require(contentType.startsWith("image/")) { "이미지 형식이 아니다" }
    }
}
