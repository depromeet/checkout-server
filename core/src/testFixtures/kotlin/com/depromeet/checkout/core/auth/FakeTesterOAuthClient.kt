package com.depromeet.checkout.core.auth

import com.depromeet.checkout.core.member.AuthProvider
import com.depromeet.checkout.core.member.MemberCredential

/** 실제 구현(infra 의 `TesterOAuthClient`)처럼 받은 코드와 이름을 그대로 사용자로 돌려주는 [OAuthClient]. */
class FakeTesterOAuthClient : OAuthClient {
    override val provider = AuthProvider.TESTER

    override fun fetchUser(authorization: OAuthAuthorization): OAuthUser = when (authorization) {
        is OAuthAuthorization.Web -> OAuthUser(provider, authorization.code, authorization.name, email = null)
    }

    override fun unlink(credential: MemberCredential) = Unit
}
