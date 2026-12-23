package com.depromeet.checkout.core.auth

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.member.AuthError
import com.depromeet.checkout.core.member.AuthProvider
import com.depromeet.checkout.core.member.MemberCredential
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 등록한 인가 코드에만 사용자를 돌려주는 [OAuthClient]. 모르는 코드는 실제 구현처럼 잘못된 인가 코드로 실패한다.
 * 연결 끊기는 끊은 제공자 사용자 ID 를 남기고, [unlinkFails] 가 참이면 실제 구현처럼 연동 실패로 끝낸다.
 * 여러 스레드가 동시에 불러도 되게 남기는 목록은 동시 접근에 안전한 리스트다. 사용자 등록은 호출하기 전에 끝낸다.
 */
class FakeOAuthClient(override val provider: AuthProvider = AuthProvider.KAKAO) : OAuthClient {
    private val users = mutableMapOf<String, OAuthUser>()

    fun register(code: String, user: OAuthUser) {
        users[code] = user
    }

    /** 테스트 확인용. 받은 리다이렉트 URI 를 순서대로 남긴다. */
    val redirectUris: MutableList<String> = CopyOnWriteArrayList()

    /** 테스트 확인용. 연결을 끊은 제공자 사용자 ID 를 순서대로 남긴다. */
    val unlinkedUserIds: MutableList<String> = CopyOnWriteArrayList()

    var unlinkFails = false

    /** 다음 연결 끊기 때 한 번 실행한다. 카카오를 기다리는 동안 같은 회원의 다른 요청이 먼저 끝나는 상황을 재현할 때 쓴다. */
    var duringNextUnlink: (() -> Unit)? = null

    override fun unlink(credential: MemberCredential) {
        duringNextUnlink?.let {
            duringNextUnlink = null
            it()
        }
        if (unlinkFails) {
            throw AppException(
                AuthError.AUTH_OAUTH_UNAVAILABLE,
                "unlink providerUserId=${credential.providerUserId}",
            )
        }
        unlinkedUserIds += credential.providerUserId
    }

    override fun fetchUser(authorization: OAuthAuthorization): OAuthUser = when (authorization) {
        is OAuthAuthorization.Web -> {
            redirectUris += authorization.redirectUri
            users[authorization.code]
                ?: throw AppException(AuthError.AUTH_INVALID_OAUTH_CODE, "code=${authorization.code}")
        }
    }
}
