package com.depromeet.checkout.core.link

/**
 * 도메인으로 정하는 사이트 규칙. 저장(플랫폼 · 수집 수준 · 같은 링크 · 화면 이름)과 수집기(`HttpLinkContentFetcher`)가 같은 표를 쓴다.
 * 원문에 접속하지 않는다. 표의 도메인은 그 도메인과 하위 도메인에만 맞는다(`a.coupang.com` 은 맞고 `fake-coupang.com` 은 아니다).
 * 범위는 `docs/plan/scope.md` "플랫폼별 수집 수준", PRD 4-1 '지원하지 않는 링크의 범위'를 따른다.
 */
object LinkSites {
    const val YOUTUBE_SHORT_HOST = "youtu.be"
    const val NAVER_BLOG_HOST = "blog.naver.com"
    const val NAVER_BLOG_MOBILE_HOST = "m.blog.naver.com"
    const val VELOG_HOST = "velog.io"
    const val TISTORY_HOST = "tistory.com"

    /** 유튜브. 도메인과 그 하위 도메인, 그리고 단축 주소 호스트([YOUTUBE_SHORT_HOST])가 YOUTUBE 다. */
    val YOUTUBE_DOMAINS = setOf("youtube.com", "youtube-nocookie.com")

    /** 블로그. 목록에 없어도 수집기는 페이지가 JSON-LD 로 블로그라고 밝히면 BLOG 로 본다. */
    val BLOG_DOMAINS = setOf(NAVER_BLOG_HOST, TISTORY_HOST, VELOG_HOST, "brunch.co.kr", "medium.com")

    /** 노션. 공개 페이지(`*.notion.site`)와 노션 앱 주소다. */
    val NOTION_DOMAINS = setOf("notion.site", "notion.so", "app.notion.com")

    private const val INSTAGRAM_DOMAIN = "instagram.com"

    /** 링크만 저장하는 곳. 요청하지 않고, 제목도 없다(C 카드). 인스타그램은 게시물 · 릴스([instagramPostCode])만 요청한다. */
    val LINK_ONLY_DOMAINS = setOf(INSTAGRAM_DOMAIN)

    /** 지원하지 않는 곳. 약관이나 봇 차단 때문에 요청하지 않고, 사이트 이름을 제목으로 준다(B 카드). */
    val UNSUPPORTED_DOMAINS = setOf(
        // SNS
        "x.com",
        "twitter.com",
        "pinterest.com",
        "pinterest.co.kr",
        "facebook.com",
        "threads.net",
        "threads.com",
        "tiktok.com",
        // 지도
        "map.kakao.com",
        "map.naver.com",
        // 쇼핑 · 선물
        "gift.kakao.com",
        "coupang.com",
        "smartstore.naver.com",
        "musinsa.com",
        "29cm.co.kr",
        "ohou.se",
        // 뉴스
        "news.naver.com",
        // 클로드 아티팩트 · 대화 공유
        "claude.ai",
        "claude.site",
    )

    /** 요청하지 않는 곳. 도메인과 그 하위 도메인을 모두 막는다. 인스타그램 게시물 · 릴스([instagramPostCode])는 부르는 쪽이 먼저 가른다. */
    val NOT_REQUESTED_DOMAINS = LINK_ONLY_DOMAINS + UNSUPPORTED_DOMAINS

    /** 화면에 보이는 플랫폼 이름. 하위 도메인이 따로 있으면(`news.naver.com`) 그것이 먼저다. */
    private val SITE_NAMES = mapOf(
        "youtube.com" to "유튜브",
        "youtube-nocookie.com" to "유튜브",
        YOUTUBE_SHORT_HOST to "유튜브",
        NAVER_BLOG_HOST to "네이버 블로그",
        TISTORY_HOST to "티스토리",
        VELOG_HOST to "벨로그",
        "brunch.co.kr" to "브런치",
        "medium.com" to "미디엄",
        "notion.site" to "노션",
        "notion.so" to "노션",
        "app.notion.com" to "노션",
        INSTAGRAM_DOMAIN to "인스타그램",
        "x.com" to "X",
        "twitter.com" to "X",
        "pinterest.com" to "핀터레스트",
        "pinterest.co.kr" to "핀터레스트",
        "facebook.com" to "페이스북",
        "threads.net" to "스레드",
        "threads.com" to "스레드",
        "tiktok.com" to "틱톡",
        "map.kakao.com" to "카카오맵",
        "map.naver.com" to "네이버 지도",
        "gift.kakao.com" to "카카오톡 선물하기",
        "coupang.com" to "쿠팡",
        "smartstore.naver.com" to "네이버 스마트스토어",
        "musinsa.com" to "무신사",
        "29cm.co.kr" to "29CM",
        "ohou.se" to "오늘의집",
        "news.naver.com" to "네이버 뉴스",
        "claude.ai" to "클로드",
        "claude.site" to "클로드",
    )

    fun platformOf(host: String): Platform = when {
        host == YOUTUBE_SHORT_HOST || host.isUnder(YOUTUBE_DOMAINS) -> Platform.YOUTUBE
        host.isUnder(BLOG_DOMAINS) -> Platform.BLOG
        host.isUnder(NOTION_DOMAINS) -> Platform.NOTION
        else -> Platform.OTHER
    }

    fun isNotRequested(host: String): Boolean = host.isUnder(NOT_REQUESTED_DOMAINS)

    /**
     * 화면에 보이는 플랫폼 이름. 표에 있으면 그 이름이고, 없으면 등록 도메인([RegistrableDomains])의 이름 부분이다
     * (`blog.example.co.kr` → `example`). 이름 부분은 실제 주인이다(`coupang.com.evil.xyz` → `evil`).
     * 이름 부분이 표의 사이트와 같은데 표에 없는 도메인(`coupang.shop`)은 진짜처럼 보이지 않게 접미사까지 준다.
     * 퓨니코드(`xn--…`)는 풀지 않는다. 풀면 다른 문자로 흉내 낸 이름이 진짜와 똑같이 보인다.
     * 등록 도메인을 정할 수 없으면(공용 접미사 자체, 모르는 접미사) `www.` 만 뗀 호스트다.
     * IP 주소, 점이 없는 호스트(`localhost`), 읽을 수 없는 주소는 null 이다.
     */
    fun platformName(url: String, domains: RegistrableDomains): String? {
        val link = LinkUrl.parse(url) ?: return null
        siteName(link.host)?.let { return it }
        if (link.isIpAddress || '.' !in link.host) return null
        val registrable = domains.registrableDomain(link.host) ?: return link.host.removePrefix("www.")
        val label = registrable.ownerLabel()
        return if (label in siteLabels(domains)) registrable else label
    }

    /** 지원하지 않는 링크([UNSUPPORTED_DOMAINS])의 제목. 사이트 이름이다. 그 밖의 주소는 null 이다. */
    fun siteTitle(url: String): String? {
        val host = LinkUrl.parse(url)?.host ?: return null
        return if (host.isUnder(UNSUPPORTED_DOMAINS)) siteName(host) else null
    }

    /** 유튜브 주소에서 영상 ID 를 뽑는다. watch · youtu.be · shorts · live · embed · v 형태를 받고, 영상이 아니면 null 이다. */
    fun youtubeVideoId(url: String): String? {
        val link = LinkUrl.parse(url) ?: return null
        val host = link.host
        val segments = link.pathSegments
        val candidate = when {
            host == YOUTUBE_SHORT_HOST -> segments.firstOrNull()
            host.isUnder(YOUTUBE_DOMAINS) -> when (segments.firstOrNull()) {
                "watch" -> link.firstQuery("v")
                // 옛 임베드 주소는 `?` 없이 `/v/{id}&hl=en` 처럼 경로 뒤에 `&` 로 값을 붙인다. youtu.be 는 이 형태가 없어 자르지 않는다.
                "shorts", "live", "embed", "v" -> segments.getOrNull(1)?.substringBefore('&')
                else -> null
            }
            else -> null
        }
        return candidate?.takeIf { YOUTUBE_VIDEO_ID.matches(it) && it !in YOUTUBE_NON_VIDEO_EMBEDS }
    }

    /**
     * 인스타그램 게시물 · 릴스 주소에서 게시물 코드를 뽑는다. `/p/` · `/reel/` · `/reels/` 뒤의 코드이고, 앞에 아이디가 있어도 된다
     * (`/{아이디}/p/{코드}`). 같은 게시물은 주소 모양이 달라도 코드가 같다. 프로필 · 스토리 · 오디오 · 공유(`/share/`) 주소는 null 이다.
     * 공유 주소의 값은 게시물 코드가 아니다.
     */
    fun instagramPostCode(url: String): String? = instagramPostPath(url)?.last()

    /**
     * 게시물을 받을 주소(`www.instagram.com/p/{코드}/`, 릴스는 `/reel/{코드}/`). 스킴과 포트는 그대로 둔다. 게시물이 아니면 null 이다.
     * 외부 AI 로도 보내는 주소라 아이디와 `?` 뒤 값(공유한 사람을 가리키는 `igsh` 등)을 뺀다.
     */
    fun instagramPostUrl(url: String): String? {
        val link = LinkUrl.parse(url) ?: return null
        val (kind, code) = instagramPostPath(url) ?: return null
        val port = if (link.port >= 0) ":${link.port}" else ""
        return "${link.scheme}://www.$INSTAGRAM_DOMAIN$port/${if (kind == "p") "p" else "reel"}/$code/"
    }

    /** 게시물 주소의 종류(`p` · `reel` · `reels`)와 코드. 게시물이 아니면 null 이다. */
    private fun instagramPostPath(url: String): List<String>? {
        val link = LinkUrl.parse(url)?.takeIf { it.host.isUnder(LINK_ONLY_DOMAINS) } ?: return null
        val segments = link.pathSegments
        val path = if (segments.size == 3 && segments[0] !in INSTAGRAM_NON_ACCOUNTS) segments.drop(1) else segments
        return path.takeIf {
            it.size == 2 && it[0] in INSTAGRAM_POST_KINDS && INSTAGRAM_CODE.matches(it[1]) && it[1] != "audio"
        }
    }

    /**
     * 네이버 블로그 글 주소를 모바일 주소(`m.blog.naver.com/{blogId}/{logNo}`)로 바꾼다. 스킴과 포트는 그대로 둔다.
     * PC 주소의 HTML 은 본문을 iframe 안에 둬서 수집기는 모바일 주소로 받는다. 글 주소가 아니면 null 이다.
     */
    fun naverBlogMobileUrl(url: String): String? {
        val link = LinkUrl.parse(url) ?: return null
        if (link.host != NAVER_BLOG_HOST && link.host != NAVER_BLOG_MOBILE_HOST) return null
        val segments = link.pathSegments
        val first = segments.firstOrNull()
        val (blogId, logNo) = when {
            // 글 보기 · 글 목록 화면(`PostView.naver?blogId=&logNo=`). 다른 `.naver` · `.nhn` 화면은 글 주소가 아니다.
            first != null && first.isNaverPage() ->
                if (first.substringBeforeLast('.') in NAVER_BLOG_POST_PAGES) {
                    link.firstQuery("blogId") to link.firstQuery("logNo")
                } else {
                    return null
                }
            // 옛 공유 주소 `/{blogId}?Redirect=Log&logNo={logNo}`
            segments.size == 1 && link.firstQuery("Redirect") == "Log" -> segments[0] to link.firstQuery("logNo")
            segments.size == 2 -> segments[0] to segments[1]
            else -> return null
        }
        if (blogId == null ||
            !NAVER_BLOG_ID.matches(blogId) ||
            logNo.isNullOrEmpty() ||
            !logNo.all { it in '0'..'9' }
        ) {
            return null
        }
        val port = if (link.port >= 0) ":${link.port}" else ""
        return "${link.scheme}://$NAVER_BLOG_MOBILE_HOST$port/$blogId/$logNo"
    }

    /** 네이버 블로그 아이디. 쿼리에서 온 값은 `/` · `?` 가 섞일 수 있어 이 형태일 때만 주소에 넣는다. */
    val NAVER_BLOG_ID = Regex("[A-Za-z0-9_-]+")

    /** [domains] 의 도메인이거나 그 하위 도메인인지. 이름을 포함하기만 한 다른 도메인은 아니다. */
    fun String.isUnder(domains: Set<String>): Boolean = domains.any { this == it || endsWith(".$it") }

    /** 등록 도메인에서 공용 접미사를 뗀 이름 부분(`example.co.kr` → `example`, `user1.github.io` → `user1`). */
    private fun String.ownerLabel(): String = substringBefore('.')

    /** 표의 사이트들의 이름 부분(coupang, naver, youtube …). 이 이름을 쓴 표 밖 도메인은 접미사까지 보여 준다. */
    private fun siteLabels(domains: RegistrableDomains): Set<String> =
        SITE_NAMES.keys.mapNotNull { domains.registrableDomain(it)?.ownerLabel() }.toSet()

    /** 가장 구체적인(긴) 도메인의 이름. */
    private fun siteName(host: String): String? = SITE_NAMES.entries
        .filter { (domain, _) -> host == domain || host.endsWith(".$domain") }
        .maxByOrNull { it.key.length }
        ?.value

    private fun String.isNaverPage(): Boolean = endsWith(".naver") || endsWith(".nhn")

    /** 쿼리의 `logNo` 로 글 하나를 가리키는 네이버 블로그 화면. 확장자(`.naver`, 옛 공유 링크의 `.nhn`)는 뗀 이름이다. */
    private val NAVER_BLOG_POST_PAGES = setOf("PostView", "PostList")

    /** 영상 ID 자리에 오지만 영상이 아닌 임베드 경로. 재생목록(`videoseries`)과 채널 라이브(`live_stream`)다. 둘 다 11자다. */
    private val YOUTUBE_NON_VIDEO_EMBEDS = setOf("videoseries", "live_stream")

    private val INSTAGRAM_POST_KINDS = setOf("p", "reel", "reels")

    /** 아이디 자리에 오지만 아이디가 아닌 경로. 뒤의 값이 게시물 코드가 아니다. */
    private val INSTAGRAM_NON_ACCOUNTS = setOf("share", "stories")

    private val INSTAGRAM_CODE = Regex("[A-Za-z0-9_-]+")

    /** 유튜브 영상 ID 는 영문 · 숫자 · `_` · `-` 11자다. */
    private val YOUTUBE_VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")
}
