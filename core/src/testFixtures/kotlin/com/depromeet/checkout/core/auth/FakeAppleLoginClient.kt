package com.depromeet.checkout.core.auth

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.member.AuthError
import com.depromeet.checkout.core.member.AuthProvider
import com.depromeet.checkout.core.member.MemberCredential
import com.depromeet.checkout.core.member.OAuthToken
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 로그인과 연결 끊기는 [FakeOAuthClient] 에 맡기고 애플에만 있는 것(콜백으로 온 이름, 서버 알림)을 더한 [AppleLoginClient].
 * 등록하지 않은 알림은 실제 구현처럼 잘못된 인가 코드로 실패한다.
 */
class FakeAppleLoginClient private constructor(private val oauth: FakeOAuthClient) :
    AppleLoginClient,
    OAuthClient by oauth {
    constructor() : this(FakeOAuthClient(AuthProvider.APPLE))

    private val notifications = mutableMapOf<String, AppleNotification>()

    /** 테스트 확인용. 연결을 끊은 로그인 수단을 순서대로 남긴다. */
    val unlinked: MutableList<MemberCredential> = CopyOnWriteArrayList()

    var unlinkFails by oauth::unlinkFails

    fun register(code: String, providerUserId: String, token: OAuthToken, email: String? = null) =
        oauth.register(code, OAuthUser(provider, providerUserId, null, email, token))

    fun registerNotification(payload: String, notification: AppleNotification) {
        notifications[payload] = notification
    }

    override fun fetchUser(authorization: OAuthAuthorization): OAuthUser = when (authorization) {
        is OAuthAuthorization.Web -> oauth.fetchUser(authorization).copy(nickname = authorization.name)
    }

    override fun unlink(credential: MemberCredential) {
        oauth.unlink(credential)
        unlinked += credential
    }

    override fun readNotification(payload: String): AppleNotification = notifications[payload]
        ?: throw AppException(AuthError.AUTH_INVALID_OAUTH_CODE, "등록하지 않은 알림")
}
