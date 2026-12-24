package com.depromeet.checkout.core.image

/**
 * 이미지 파일을 두는 곳. 파일은 비공개이고, [viewUrl] 이 준 주소로만 정해진 시간 동안 열린다.
 *
 * 누구의 이미지인지는 모른다. 주소를 주거나 지우기 전에 부르는 쪽이 소유를 확인한다.
 * 주소는 가진 사람이면 누구나 기한까지 열 수 있으므로 로그와 DB 에 남기지 않는다. DB 에는 [ImageKey] 를 둔다.
 */
interface ImageStorage {
    fun upload(key: ImageKey, image: ImageFile)

    /** 이미지를 볼 주소. 외부 호출 없이 만든다. 파일이 있는지는 확인하지 않는다. */
    fun viewUrl(key: ImageKey): String

    /** 없는 이미지를 지워도 성공이다. */
    fun delete(key: ImageKey)
}
