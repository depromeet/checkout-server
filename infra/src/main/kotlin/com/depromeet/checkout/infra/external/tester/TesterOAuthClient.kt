package com.depromeet.checkout.infra.external.tester

import com.depromeet.checkout.core.auth.OAuthAuthorization
import com.depromeet.checkout.core.auth.OAuthClient
import com.depromeet.checkout.core.auth.OAuthUser
import com.depromeet.checkout.core.member.AuthProvider
import com.depromeet.checkout.core.member.MemberCredential
import org.springframework.context.annotation.Profile
import org.springframework.stereotype.Component

/** 개발용 테스트 회원의 제공자. 연결된 바깥 서비스가 없어 탈퇴할 때 끊을 것이 없다. 운영에는 만들지 않는다. */
@Profile("!prod")
@Component
class TesterOAuthClient : OAuthClient {
    override val provider = AuthProvider.TESTER

    /** 인가 코드 자리에 테스트 회원의 식별자가 온다(`TesterLoginService`). 바깥에서 이 제공자로 로그인하는 API 는 없다. */
    override fun fetchUser(authorization: OAuthAuthorization): OAuthUser = when (authorization) {
        is OAuthAuthorization.Web -> OAuthUser(provider, authorization.code, authorization.name, email = null)
    }

    override fun unlink(credential: MemberCredential) = Unit
}
