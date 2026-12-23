package com.depromeet.checkout.core.member

/**
 * 사용자가 제공자 로그인 화면에서 허락한 결과로, 클라이언트가 서버에 보낸 값. 어디서 로그인했는지마다 담는 값과 제공자와 교환하는 방식이
 * 다르다. 앱이 제공자 SDK 로 로그인하면 리다이렉트 URI 가 없고, 제공자가 앱에 준 client_id 도 웹과 다를 수 있다.
 * 로그인하는 곳이 늘면 경우를 더하고, 제공자 구현([OAuthClient])마다 받을지와 어떤 client_id 를 쓸지 정한다.
 */
sealed interface OAuthAuthorization {
    /** 웹(앱 안의 웹뷰 포함) 로그인. [redirectUri] 는 인가 코드를 받은 웹 콜백 주소다. */
    data class Web(val code: String, val redirectUri: String) : OAuthAuthorization {
        /** 인가 코드와 사용자가 보낸 주소가 로그에 남지 않게 한다. */
        override fun toString(): String = "Web"
    }
}
