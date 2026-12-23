package com.depromeet.checkout.core.link

/**
 * 호스트의 등록 도메인. 공용 접미사(`com`, `co.kr`, `github.io` …) 바로 아래 이름이다(`blog.example.co.kr` → `example.co.kr`).
 * 화면 이름(`platformName`)에서 하위 도메인을 떼고 실제 주인 도메인만 보이게 하는 데 쓴다. 원문에 접속하지 않는다.
 * 구현은 infra(`external/link`)에 둔다. 공용 접미사 목록을 담은 라이브러리를 core 에 들이지 않으려고 경계로 뺐다.
 */
fun interface RegistrableDomains {
    /** [host] 는 소문자 ASCII(퓨니코드) 호스트다. 공용 접미사 자체이거나 공용 접미사로 끝나지 않으면 null 이다. */
    fun registrableDomain(host: String): String?
}
