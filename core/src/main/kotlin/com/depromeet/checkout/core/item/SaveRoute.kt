package com.depromeet.checkout.core.item

/** 저장물을 어떻게 담았는지. 지표에만 쓴다(docs/metrics.md 4절). */
enum class SaveRoute {
    /** 웹에서 링크를 붙여 넣거나 이미지 한 장을 담음. */
    DIRECT,

    /** 앱 공유 시트. */
    SHARE_SHEET,

    /** 한 번에 가져오기. 고른 곳은 [ImportSource] 다. */
    BATCH,
}

/** 한 번에 가져올 때 고른 곳. 지표에만 쓴다. */
enum class ImportSource { KAKAO_TALK, NOTION, BROWSER_BOOKMARK }
