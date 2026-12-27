package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.link.Platform

/** 원문 보기로 여는 주소. 저장물 상세(S-3)와 채팅의 관련 저장물이 같은 규칙을 쓴다. */
object OriginalUrl {
    /** [item] 의 원문 보기 주소. 이미지 저장물이면 이미지를 여는 주소([imageUrl])다. */
    fun of(item: SavedItem, imageUrl: String?): String {
        val url = item.originalUrl ?: return checkNotNull(imageUrl) { "이미지 저장물에는 이미지 주소가 있어야 한다" }
        return withStart(url, item.platform, item.videoStartSeconds)
    }

    private val START_PARAM = Regex("[?&]t=")

    /**
     * 유튜브 영상의 시작 시점(초)을 쿼리 `t` 로 붙인다. 쿼리에 이미 `t` 가 있으면 그대로 둔다.
     * 프래그먼트(`#` 뒤)는 쿼리가 아니므로 그 앞에 붙이고, 프래그먼트 안의 `t` 는 보지 않는다.
     * PRD IMPORT-02 를 따른다.
     */
    fun withStart(url: String, platform: Platform, startSeconds: Int?): String {
        if (platform != Platform.YOUTUBE || startSeconds == null) return url
        val base = url.substringBefore('#')
        if (START_PARAM.containsMatchIn(base)) return url
        val fragment = url.substring(base.length)
        val separator = if (base.contains('?')) '&' else '?'
        return "$base${separator}t=$startSeconds$fragment"
    }
}
