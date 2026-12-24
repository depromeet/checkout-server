package com.depromeet.checkout.core.image

import java.util.UUID

/** 저장소 안의 파일 이름(`photos/<UUID>`). 추측할 수 없게 무작위로 만들고, 회원이나 저장물 번호를 넣지 않는다. */
data class ImageKey(val value: String) {
    init {
        require(FORMAT.matches(value)) { "이미지 파일 이름의 형식이 아니다" }
    }

    companion object {
        private val FORMAT = Regex(
            ImageFolder.entries.joinToString("|", "(", ")") { it.path } + "/[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}",
        )

        fun create(folder: ImageFolder) = ImageKey("${folder.path}/${UUID.randomUUID()}")
    }
}

/** 이미지를 나눠 두는 폴더. [path] 는 저장된 파일 이름에 들어가므로 바꾸지 않는다. */
enum class ImageFolder(val path: String) {
    /** 사용자가 올린 사진 · 스크린샷. */
    PHOTO("photos"),

    /** 링크 원문의 대표 이미지를 복사한 것. */
    THUMBNAIL("thumbnails"),
}
