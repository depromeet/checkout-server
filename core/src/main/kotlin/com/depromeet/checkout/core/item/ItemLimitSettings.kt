package com.depromeet.checkout.core.item

/**
 * 가져오기 한도. 하루 한도는 한국 시간 자정에, 일주일 한도는 월요일 00:00(한국 시간)에 새로 센다.
 * 값은 실행 모듈이 설정(`item.limit.*`, application.yml)으로 채우고, 여기에는 기본값을 두지 않는다.
 * 값은 PRD 4-1 을 따른다.
 */
data class ItemLimitSettings(
    /** 링크 저장(I-1)의 일주일 한도. 새로 만든 저장물을 세고, 지운 것도 센다. */
    val linkWeekly: Int,
    /** 다시 정리(I-3). E3-7 에서 센다. */
    val retryDaily: Int,
    /** 메모를 써서 하는 메모 자동 분류(S-6). 결과가 나온 것만 센다. */
    val reclassifyDaily: Int,
    /** 이미지 담기(I-11)의 일주일 한도. 새로 만든 저장물을 세고, 지운 것도 센다. */
    val imageWeekly: Int,
    /** 한 번에 담을 수 있는 이미지 수(I-7). 이미지 API 를 꺼 두었으면(`item.image.enabled`) 0 이고, 이미지는 한 번에 담을 수 없다. */
    val imageBatch: Int,
) {
    init {
        require(retryDaily >= 1 && reclassifyDaily >= 1) { "하루 한도는 1 이상이다" }
        require(imageBatch >= 0) { "한 번에 담을 수 있는 이미지 수는 0 이상이다" }
        require(linkWeekly >= 1 && imageWeekly >= 1) { "일주일 한도는 1 이상이다" }
    }
}
