package com.depromeet.checkout.infra.external.link

import com.depromeet.checkout.core.link.RegistrableDomains
import com.google.common.net.InternetDomainName
import org.springframework.stereotype.Component

/**
 * Guava 에 들어 있는 Public Suffix List 로 등록 도메인을 정한다. 목록은 Guava 버전에 묶여 있어, 새 접미사는 Guava 를 올려야 반영된다.
 * 하위 도메인마다 주인이 다른 사설 접미사(`github.io`, `blogspot.com`)도 접미사로 본다.
 */
@Component
class GuavaRegistrableDomains : RegistrableDomains {
    override fun registrableDomain(host: String): String? {
        val name = try {
            InternetDomainName.from(host)
        } catch (e: IllegalArgumentException) {
            return null
        }
        // 접미사 자체이거나 아는 접미사로 끝나지 않으면 topPrivateDomain 이 예외를 던지므로 먼저 거른다.
        if (!name.isUnderPublicSuffix) return null
        return name.topPrivateDomain().toString()
    }
}
