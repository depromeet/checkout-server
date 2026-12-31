package com.depromeet.checkout.core.link

/**
 * 링크에서 분석 재료를 받아 온다. 구현은 infra 의 `external/link` 에 둔다(`docs/architecture.md` 경계 인터페이스).
 * 외부 오류(시간 초과, 오류 응답, 호출 한도 초과)는 [LinkError] 로 된 `AppException` 을 던진다. 받지 않기로 한 경우는 [FetchedLink.miss] 로 돌려준다.
 */
interface LinkContentFetcher {
    fun fetch(url: String): FetchedLink
}

/** 수집 결과. [title]·[ogImageUrl] 은 저장하고, [author]·[description]·[body] 는 분석에만 쓴다. */
data class FetchedLink(
    /** 마지막으로 다룬 주소. 받았으면 받은 주소(네이버 블로그는 바꾼 모바일 주소), 못 받았으면 마지막으로 요청했거나 요청하지 않은 주소다. 분석에만 쓰고, 저장물의 주소는 바꾸지 않는다. */
    val finalUrl: String,
    val platform: Platform,
    val collectLevel: CollectLevel,
    val title: String?,
    /** 유튜브 채널 이름. 외부 AI 로 보내므로, 다른 링크에서는 글쓴이 이름을 뽑지 않고 null 로 둔다. */
    val author: String?,
    val description: String?,
    /** 본문. 분석에만 쓰고 저장하지 않는다. */
    val body: String?,
    /** 대표 이미지 주소. 유튜브는 썸네일이다. */
    val ogImageUrl: String?,
    /** 수집 누락. 내용을 다 받았으면 null 이다. 작업을 실패로 끝낼지는 분석이 정한다. */
    val miss: FetchMiss?,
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
}
