package com.depromeet.checkout.core.auth

import java.time.Duration
import java.time.Instant

/** 회원 번호와 발급 시각을 그대로 담은 문자열을 액세스 토큰으로 준다. 공유 시트용이면 끝에 `:share` 를 붙인다. 만료는 30분 뒤다. */
class FakeAccessTokenIssuer : AccessTokenIssuer {
    override fun issue(memberId: Long, issuedAt: Instant, shareSession: Boolean): AccessToken = AccessToken(
        "access:$memberId:${issuedAt.epochSecond}" + if (shareSession) ":share" else "",
        issuedAt.plus(VALIDITY),
    )

    companion object {
        val VALIDITY: Duration = Duration.ofMinutes(30)
    }
}
