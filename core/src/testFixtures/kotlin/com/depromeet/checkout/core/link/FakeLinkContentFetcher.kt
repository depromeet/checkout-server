package com.depromeet.checkout.core.link

/** 정해 둔 수집 결과를 돌려주는 [LinkContentFetcher]. [failWith] 를 주면 실제 구현이 외부 오류를 바꿔 던지듯 그 예외를 던진다. */
class FakeLinkContentFetcher(var result: (String) -> FetchedLink = { fetchedLink(it) }) : LinkContentFetcher {
    var failWith: RuntimeException? = null

    /** 테스트 확인용: 받은 주소. */
    val requests = mutableListOf<String>()

    override fun fetch(url: String): FetchedLink {
        requests += url
        failWith?.let { throw it }
        return result(url)
    }
}

/** 테스트용 수집 결과. 기본은 본문까지 받은 블로그 글이다. */
fun fetchedLink(
    url: String = "https://blog.example.com/1",
    title: String? = "수집한 제목",
    description: String? = "설명",
    body: String? = "본문",
    miss: FetchMiss? = null,
    collectLevel: CollectLevel = CollectLevel.AUTO,
): FetchedLink = FetchedLink(
    finalUrl = url,
    platform = Platform.BLOG,
    collectLevel = collectLevel,
    title = title,
    author = null,
    description = description,
    body = body,
    ogImageUrl = "https://img.example.com/fetched.png",
    miss = miss,
)
