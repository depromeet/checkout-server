package com.depromeet.checkout.core.member

/** 가입 결과. 같은 제공자 계정의 활성 로그인 수단이 이미 있으면 회원도 로그인 수단도 저장하지 않는다. */
sealed interface SignUpResult {
    data class SignedUp(val member: Member) : SignUpResult

    /** 확인한 뒤 가입하기 전에 같은 제공자 계정이 먼저 가입했다(같은 계정의 첫 로그인이 동시에 옴). [memberId] 는 먼저 가입한 회원이다. */
    data class AlreadySignedUp(val memberId: Long) : SignUpResult
}
