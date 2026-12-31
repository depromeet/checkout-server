package com.depromeet.checkout.core.link

/**
 * 링크에서 분석 재료를 받아 온다. 구현은 infra 의 `external/link` 에 둔다(`docs/architecture.md` 경계 인터페이스).
 * 외부 오류(시간 초과, 오류 응답, 호출 한도 초과)는 [LinkError] 로 된 `AppException` 을 던진다. 받지 않기로 한 경우는 [FetchedLink.miss] 로 돌려준다.
 */
interface LinkContentFetcher {
    fun fetch(url: String): FetchedLink

    /**
     * 인스타그램 게시물의 대표 이미지([FetchedLink.ogImageUrl])를 내려받는다. 주소가 며칠 뒤 만료돼 파일을 복사해 두려는 것이다.
     * 인스타그램 이미지 서버가 아닌 주소와 이미지로 받을 수 없는 응답(너무 큰 파일, 다른 주소로 넘김 등)은 null 이다.
     */
    fun fetchPostImage(url: String): ByteArray?
}

/** 수집 결과. [title]·[ogImageUrl] 은 저장하고, [author]·[description]·[body] 는 분석에만 쓴다. [instagramPost] 면 [title]·[ogImageUrl] 도 저장하지 않는다. */
data class FetchedLink(
    /** 마지막으로 다룬 주소. 받았으면 받은 주소(네이버 블로그는 바꾼 모바일 주소), 못 받았으면 마지막으로 요청했거나 요청하지 않은 주소다. 분석에만 쓰고, 저장물의 주소는 바꾸지 않는다. */
    val finalUrl: String,
    val platform: Platform,
    val collectLevel: CollectLevel,
    val title: String?,
    /** 유튜브 채널 이름. 외부 AI 로 보내므로, 다른 링크에서는 글쓴이 이름을 뽑지 않고 null 로 둔다. 인스타그램 계정 이름은 [title] 에 있다. */
    val author: String?,
    val description: String?,
    /** 본문. 분석에만 쓰고 저장하지 않는다. */
    val body: String?,
    /** 대표 이미지 주소. 유튜브는 썸네일이다. */
    val ogImageUrl: String?,
    /** 수집 누락. 내용을 다 받았으면 null 이다. 작업을 실패로 끝낼지는 분석이 정한다. */
    val miss: FetchMiss?,
    /**
     * 글을 받은 인스타그램 게시물 · 릴스인지. [title] 은 미리보기 제목("OO on Instagram")이라 저장하지 않고 분석이 제목을 만든다.
     * [ogImageUrl] 은 며칠 뒤 만료돼 저장하지 않고 파일을 복사한다. [body] 는 게시물 글이다.
     */
    val instagramPost: Boolean = false,
    /**
     * [miss] 하나로 묶인 경우를 로그에서 가르는 상세(응답 상태, 로그인 화면으로 넘김 등). 지금은 [FetchMiss.POST_UNREADABLE] 만 준다.
     * 로그에만 쓰고 처리를 가르지 않는다. 주소는 넣지 않는다.
     */
    val missDetail: String? = null,
)

/** 수집이 내용을 받지 못한 이유. */
enum class FetchMiss {
    /** 약관이나 봇 차단 때문에 요청하지 않기로 한 곳이거나, 요청하지 않는 주소 형태(영상이 아닌 유튜브 주소 등)다. */
    NOT_REQUESTED,

    /**
     * 비공개 페이지라 받지 못했다. 수집기는 노션의 404만 이렇게 본다. 권한 오류 응답(401·403)은 [LinkError.LINK_BLOCKED] 예외다.
     * 분석은 [LinkError.LINK_NOT_FOUND] · [LinkError.LINK_BLOCKED] 도 이것과 같이 링크만 저장한다.
     */
    BLOCKED,

    /** 사설망·메타데이터처럼 서버 안쪽을 가리키거나, 허용하지 않는 형태의 주소라 요청하지 않았다. */
    UNSAFE_ADDRESS,

    /** 사이트의 robots.txt 가 이 주소를 막아 요청하지 않았다. */
    ROBOTS_DISALLOWED,

    /** 다른 주소로 넘기는 응답이 너무 많이 이어져 더 따라가지 않았다. */
    TOO_MANY_REDIRECTS,

    /** 응답이 HTML 이 아니라(PDF, 이미지, 텍스트 파일 등) 내용을 읽지 않았다. */
    NOT_HTML,

    /** 인스타그램 게시물을 읽지 못했다(비공개 · 지워짐 · 인스타그램이 막음). 정리 실패가 아니라 링크만 저장한다(PRD 4-1). */
    POST_UNREADABLE,

    /** 인스타그램 게시물에 글이 없거나 이모지 · 해시태그 · @태그뿐이다. 이미지를 외부 AI 로 보내기 전까지 링크만 저장한다. */
    POST_WITHOUT_TEXT,
}
