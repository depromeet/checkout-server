package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.link.CollectLevel
import com.depromeet.checkout.core.link.LinkSites
import com.depromeet.checkout.core.link.LinkUrl
import com.depromeet.checkout.core.link.Platform

/**
 * 저장할 링크와 주소로 정하는 값. 원문에 접속하지 않는다.
 *
 * 같은 링크는 [normalizedUrl] 로 가린다. 범위는 PRD 4-1 '같은 링크로 보는 범위' · '다른 링크로 보는 것'이다.
 * 범위가 바뀌면 [normalize] 만 고친다.
 */
data class SavedLink(
    /** 사용자가 넣은 링크 그대로. */
    val originalUrl: String,
    val normalizedUrl: String,
    /** [normalizedUrl] 의 SHA-256 (16진수 64자). */
    val normalizedUrlHash: String,
    val platform: Platform,
    val collectLevel: CollectLevel,
    /** 지원하지 않는 링크는 사이트 이름이다. 그 밖에는 정리하며 채워져 null 이다. */
    val title: String?,
    /** 유튜브 영상의 시작 시점(초). 같은 링크를 가릴 때는 보지 않는다. */
    val videoStartSeconds: Int?,
) {
    companion object {
        /** 호스트를 읽을 수 없는 주소는 `ITEM_INVALID_URL` 이다. */
        fun of(url: String): SavedLink {
            val link = LinkUrl.parse(url) ?: throw AppException(ItemError.ITEM_INVALID_URL, "호스트를 읽을 수 없다")
            val postCode = LinkSites.instagramPostCode(url)
            val notRequested = postCode == null && LinkSites.isNotRequested(link.host)
            val platform = if (notRequested) Platform.OTHER else LinkSites.platformOf(link.host)
            val videoId = if (platform == Platform.YOUTUBE) LinkSites.youtubeVideoId(url) else null
            val normalized = normalize(link, url, videoId, postCode)
            return SavedLink(
                originalUrl = url,
                normalizedUrl = normalized,
                normalizedUrlHash = sha256(normalized.toByteArray()),
                platform = platform,
                collectLevel = when {
                    notRequested -> CollectLevel.LINK_MEMO
                    // 영상이 아닌 유튜브 주소(채널, 재생목록)는 요청하지 않고 링크만 저장한다.
                    platform == Platform.YOUTUBE && videoId == null -> CollectLevel.LINK_MEMO
                    else -> CollectLevel.AUTO
                },
                title = LinkSites.siteTitle(url),
                videoStartSeconds = videoId?.let { (link.firstQuery("t") ?: link.firstQuery("start"))?.let(::seconds) },
            )
        }

        /**
         * 같은 링크면 같은 값이 되게 다듬는다.
         * - 유튜브 영상은 영상 ID 만 남긴다(짧은 주소 · 모바일 주소 · 시작 시점 · 공유 값이 달라도 같다)
         * - 인스타그램 게시물 · 릴스는 게시물 코드만 남긴다(`/p/` · `/reel/` · `/reels/`, 아이디, `?` 뒤 값이 달라도 같다)
         * - 네이버 블로그 글은 PC 글 주소로 바꾼다(모바일 · 글 보기 화면 주소가 같다)
         * - 그 밖에는 스킴(https), `www.`, 기본 포트, 끝 `/`, `#` 뒤, 추적용 쿼리 값을 뗀다. 경로와 다른 쿼리 값은 그대로 둔다
         * - 단축 링크는 풀지 않는다
         */
        private fun normalize(link: LinkUrl, url: String, videoId: String?, postCode: String?): String {
            if (videoId != null) return "https://youtube.com/watch?v=$videoId"
            if (postCode != null) return "https://instagram.com/p/$postCode"
            LinkSites.naverBlogMobileUrl(url)?.let { mobile ->
                return "https://${LinkSites.NAVER_BLOG_HOST}${LinkUrl.parse(mobile)!!.path}"
            }
            // IPv6 는 대괄호로 감싸야 포트와 섞이지 않는다.
            val host = link.host.removePrefix("www.").let { if (':' in it) "[$it]" else it }
            // 입력한 스킴의 기본 포트만 뗀다. https 로 맞추므로 `https://a.com:80` 은 `https://a.com` 과 다르다.
            val defaultPort = if (link.scheme == "http") 80 else 443
            val port = if (link.port == -1 || link.port == defaultPort) "" else ":${link.port}"
            val path = link.path.trimEnd('/')
            val query = link.queryParams.filterNot { (name, _) -> name.isTracking() }
                .joinToString("&") { (name, value) -> if (value == null) name else "$name=$value" }
            return "https://$host$port$path" + if (query.isEmpty()) "" else "?$query"
        }

        /** 시작 시점 `90`, `90s`, `1m30s`, `1h2m3s` 를 초로 읽는다. 읽을 수 없으면 null 이다. */
        private fun seconds(value: String): Int? {
            value.toIntOrNull()?.let { return it.takeIf { s -> s >= 0 } }
            val m = DURATION.matchEntire(value)?.takeIf { value.isNotEmpty() } ?: return null
            val (h, min, s) = m.destructured
            val total = (h.toLongOrNull() ?: 0) * 3600 + (min.toLongOrNull() ?: 0) * 60 + (s.toLongOrNull() ?: 0)
            return total.takeIf { it <= Int.MAX_VALUE }?.toInt()
        }

        private fun String.isTracking(): Boolean = lowercase().let { it.startsWith("utm_") || it in TRACKING_PARAMS }

        private val DURATION = Regex("""(?:([0-9]{1,6})h)?(?:([0-9]{1,6})m)?(?:([0-9]{1,9})s)?""")

        /** 광고 · 공유 추적용 쿼리 값. `utm_` 으로 시작하는 값도 뗀다. */
        private val TRACKING_PARAMS = setOf(
            "fbclid", "gclid", "dclid", "gbraid", "wbraid", "msclkid", "yclid",
            "igshid", "igsh", "mc_cid", "mc_eid", "_ga", "_gl",
        )
    }
}
