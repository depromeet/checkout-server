package com.depromeet.checkout.core.member

import java.time.Instant

/** 회원의 로그인 수단. [revokedAt] 이 있으면 로그인에 쓰지 않고, 같은 제공자 계정으로 새로 가입할 수 있다. */
data class MemberCredential(
    val id: Long?,
    val memberId: Long,
    val provider: AuthProvider,
    val providerUserId: String,
    val createdAt: Instant,
    val revokedAt: Instant?,
    /**
     * 탈퇴할 때 연결을 끊는 데 쓰는 제공자 토큰. 애플만 있고, 탈퇴하면 지운다.
     * 연결을 끊지 못한 채 탈퇴했으면 남아 있고, 탈퇴 30일 뒤 로그인 수단과 함께 지운다.
     */
    val oauthToken: OAuthToken? = null,
) {
    init {
        require(providerUserId.isNotBlank() && providerUserId.length <= PROVIDER_USER_ID_MAX) {
            "제공자 사용자 ID 는 1~${PROVIDER_USER_ID_MAX}자다"
        }
    }

    companion object {
        const val PROVIDER_USER_ID_MAX = 100

        fun create(memberId: Long, provider: AuthProvider, providerUserId: String, now: Instant): MemberCredential =
            MemberCredential(
                id = null,
                memberId = memberId,
                provider = provider,
                providerUserId = providerUserId,
                createdAt = now,
                revokedAt = null,
            )
    }
}

enum class AuthProvider {
    KAKAO,
    APPLE,

    /** 개발용 테스트 회원. 바깥 서비스가 없고 운영에는 이 값의 회원이 없다. */
    TESTER,
}
