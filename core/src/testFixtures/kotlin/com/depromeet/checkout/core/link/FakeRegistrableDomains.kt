package com.depromeet.checkout.core.link

/**
 * 정해 둔 공용 접미사만 아는 [RegistrableDomains]. 실제 구현(Public Suffix List)과 같은 계약을 따른다:
 * 가장 긴 접미사 바로 아래 이름을 주고, 접미사 자체이거나 아는 접미사로 끝나지 않으면 null 이다.
 */
class FakeRegistrableDomains(
    private val suffixes: Set<String> =
        setOf("com", "net", "xyz", "shop", "io", "github.io", "kr", "co.kr", "be", "so", "site", "ai", "se"),
) : RegistrableDomains {
    override fun registrableDomain(host: String): String? {
        val suffix = suffixes.filter { host == it || host.endsWith(".$it") }.maxByOrNull { it.length } ?: return null
        if (host == suffix) return null
        val label = host.removeSuffix(".$suffix").substringAfterLast('.')
        return "$label.$suffix"
    }
}
