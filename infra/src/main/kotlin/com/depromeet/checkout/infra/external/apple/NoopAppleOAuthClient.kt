package com.depromeet.checkout.infra.external.apple

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.member.AuthError
import com.depromeet.checkout.core.member.AuthProvider
import com.depromeet.checkout.core.member.MemberCredential
import com.depromeet.checkout.core.member.OAuthAuthorization
import com.depromeet.checkout.core.member.OAuthClient
import com.depromeet.checkout.core.member.OAuthUser
import org.springframework.stereotype.Component

/**
 * 애플 로그인 자리. 애플을 부르지 않고 모두 거절한다. 실제 구현(#285)을 넣을 때 이 클래스를 지운다.
 * 연결 끊기도 조용히 넘기지 않는다. 애플 연결을 끊지 않은 채 탈퇴가 끝나는 것을 막는다.
 */
@Component
class NoopAppleOAuthClient : OAuthClient {
    override val provider = AuthProvider.APPLE

    override fun fetchUser(authorization: OAuthAuthorization): OAuthUser = throw notSupported("로그인")

    override fun unlink(credential: MemberCredential): Unit = throw notSupported("연결 끊기")

    private fun notSupported(step: String) =
        AppException(AuthError.AUTH_PROVIDER_NOT_SUPPORTED, "애플 로그인을 아직 구현하지 않았다: step=$step")
}
