package com.depromeet.checkout.core.member

/**
 * 연결을 끊을 때 쓰려고 저장하는 제공자 토큰. 지금은 애플만 쓴다. [encryptedRefreshToken] 은 연동 구현이 암호화한 값이라 `core` 는 원문을 모른다.
 * [clientId] 는 로그인한 곳의 client_id 다. 애플은 토큰을 받은 client_id 로만 취소할 수 있다.
 */
data class OAuthToken(val encryptedRefreshToken: String, val clientId: String) {
    /** 암호화한 값도 로그에 남지 않게 한다. */
    override fun toString(): String = "OAuthToken"
}
