package com.depromeet.checkout.core.member

import java.time.Instant

interface MemberRepository {
    /**
     * 회원 행을 저장한다. 약관 동의 이력([Member.termsAgreements])은 처음 저장(삽입)할 때만 쓰고,
     * 이미 있는 회원을 저장할 때는 바꾸지 않는다. 이력은 [appendTermsAgreements] 로 더한다.
     */
    fun save(member: Member): Member

    fun findById(id: Long): Member?

    /** 회원 행을 잠그고(`for update`) 돌려준다. 호출한 쪽의 트랜잭션 안에서 부른다. 같은 회원의 요청을 차례대로 처리할 때 쓴다. */
    fun lockById(id: Long): Member?

    /** 같은 제공자 계정의 활성 로그인 수단이 이미 있으면 유일 제약 위반으로 실패한다. */
    fun saveCredential(credential: MemberCredential): MemberCredential

    fun findCredentials(memberId: Long): List<MemberCredential>

    /** 연결을 끊지 않은 로그인 수단. 로그인할 때 회원을 찾는다. */
    fun findActiveCredential(provider: AuthProvider, providerUserId: String): MemberCredential?

    /**
     * 회원과 그 회원의 첫 로그인 수단을 함께 저장한다. 같은 제공자 계정의 활성 로그인 수단이 이미 있으면 둘 다 저장하지 않고
     * [SignUpResult.AlreadySignedUp] 으로 그 회원을 알린다. 유일 제약 위반을 예외로 던지지 않는다.
     */
    fun signUp(member: Member, provider: AuthProvider, providerUserId: String): SignUpResult

    /**
     * [memberId] 의 활성 로그인 수단에 제공자 토큰을 저장한다. 이미 있으면 덮어쓴다.
     * 활성 로그인 수단이 없으면(그사이 탈퇴) 아무것도 바꾸지 않고 거짓이다. 같은 제공자 계정으로 다시 가입한 새 회원의 것도 바꾸지 않는다.
     */
    fun saveOAuthToken(memberId: Long, provider: AuthProvider, token: OAuthToken): Boolean

    /**
     * [memberId] 의 로그인 수단과 같은 제공자 계정으로 가입한 회원 ID. 연결을 끊은 로그인 수단도 본다.
     * 탈퇴 뒤 같은 제공자 계정으로 다시 가입한 회원들이 나온다. 로그인 수단이 있으면 [memberId] 자신도 들어 있고, 없으면 빈 집합이다.
     */
    fun findSameAccountMemberIds(memberId: Long): Set<Long>

    /**
     * 탈퇴한 회원([Member.withdraw] 의 결과)의 상태와 탈퇴 시각을 저장하고, 그 회원의 연결을 끊지 않은 로그인 수단을 탈퇴 시각으로 끊는다.
     * 끊은 로그인 수단의 제공자 토큰([MemberCredential.oauthToken])은 지운다. [keepOAuthToken] 이 참이면 남긴다.
     * DB 의 회원 행이 아직 활성일 때만 바꾸는 조건부 갱신이라, 같은 회원의 탈퇴가 동시에 와도 하나만 참을 돌려준다.
     * 이미 탈퇴한 회원이면 아무것도 바꾸지 않고 거짓이다. 끊은 로그인 수단의 제공자 계정으로는 새로 가입할 수 있다.
     */
    fun withdraw(member: Member, keepOAuthToken: Boolean = false): Boolean

    /**
     * 약관 동의 이력 뒤에 [agreements] 를 붙이고 수정 시각을 [now] 로 바꾼다. 행을 읽지 않고 DB 에서 붙여,
     * 동시에 와도 한쪽 기록이 사라지지 않는다. 갱신한 행 수(회원이 없으면 0)를 돌려준다.
     */
    fun appendTermsAgreements(memberId: Long, agreements: List<TermsAgreement>, now: Instant): Int

    /** 탈퇴 시각이 [before] 보다 이른 탈퇴 회원. 먼저 탈퇴한 회원부터다. */
    fun findWithdrawnBefore(before: Instant): List<WithdrawnMember>

    /**
     * 탈퇴 시각이 [before] 보다 이른 탈퇴 회원의 행과 로그인 수단을 모두 없애고 참을 돌려준다. 되돌릴 수 없다.
     * 그런 회원이 아니면(활성, 아직 [before] 전에 탈퇴하지 않음, 없음) 아무것도 없애지 않고 거짓이다.
     */
    fun purgeWithdrawn(memberId: Long, before: Instant): Boolean
}
