package com.depromeet.checkout.core.auth

import java.time.Instant

/** 액세스 토큰 발급. 형식(JWT)과 서명·만료 시간은 구현이 정한다. */
interface AccessTokenIssuer {
    /** [shareSession] 이면 앱 공유 시트용 표시([SHARE_SESSION_CLAIM])를 넣는다. */
    fun issue(memberId: Long, issuedAt: Instant, shareSession: Boolean): AccessToken

    companion object {
        /**
         * 앱 공유 시트용 액세스 토큰에만 true 로 넣는 표시의 이름. 없으면 웹으로 본다.
         * 담은 경로와 방문 지표를 웹과 나누는 데만 쓰고, 권한 판단에는 쓰지 않는다.
         */
        const val SHARE_SESSION_CLAIM = "share_session"
    }
}

data class AccessToken(val value: String, val expiresAt: Instant)
