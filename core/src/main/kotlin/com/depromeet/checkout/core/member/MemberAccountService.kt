package com.depromeet.checkout.core.member

import org.springframework.stereotype.Service
import java.time.Instant

/**
 * 제공자 계정으로 회원을 가입 · 탈퇴시키고, 연결을 끊을 때 쓸 제공자 토큰을 저장하고, 같은 제공자 계정으로 가입했던 회원을 찾는다.
 * 로그인 제공자를 확인하고 연결을 끊는 일은 로그인 기능(`core/auth`)이 하고, 회원 행을 바꾸는 일만 여기에 맡긴다.
 *
 * 로그인 · 저장물 · 채팅 · LLM 이 부르므로 회원 저장소 말고는 의존하지 않는다. 이유는 docs/architecture.md 7장 "회원 구현 규칙".
 */
@Service
class MemberAccountService(private val memberRepository: MemberRepository) {
    /**
     * 회원과 첫 로그인 수단을 한 번에 저장한다. 같은 제공자 계정이 먼저 가입했으면 저장하지 않고 그 회원을 알린다.
     * [nickname] 이 없으면(제공 동의 안 함) 기본 닉네임을 쓰고, 길면 자른다.
     */
    fun signUp(
        provider: AuthProvider,
        providerUserId: String,
        nickname: String?,
        email: String?,
        now: Instant,
    ): SignUpResult = memberRepository.signUp(Member.create(nicknameOf(nickname), email, now), provider, providerUserId)

    /**
     * [memberId] 의 활성 로그인 수단에 연결을 끊을 때 쓸 제공자 토큰을 저장한다. 이미 있으면 덮어쓴다.
     * 활성 로그인 수단이 없으면(그사이 탈퇴) 아무것도 바꾸지 않고 거짓이다.
     */
    fun saveOAuthToken(memberId: Long, provider: AuthProvider, token: OAuthToken): Boolean =
        memberRepository.saveOAuthToken(memberId, provider, token)

    /**
     * [Member.withdraw] 의 결과 [withdrawn] 을 저장하고 그 회원의 로그인 수단을 끊는다. 회원이 아직 활성일 때만 저장하고 참을 돌려준다.
     * 호출한 쪽에 트랜잭션이 있으면 함께 커밋되고 함께 되돌아간다. [keepOAuthToken] 이 참이면 제공자 토큰을 지우지 않는다(연결을 끊지 못했을 때).
     *
     * 제공자 연결 끊기와 리프레시 토큰 삭제는 하지 않는다. 회원을 탈퇴시키려면 로그인 기능의 `AuthService.withdraw` 를 부른다.
     */
    fun withdraw(withdrawn: Member, keepOAuthToken: Boolean = false): Boolean =
        memberRepository.withdraw(withdrawn, keepOAuthToken)

    /**
     * [memberId] 와 같은 제공자 계정으로 가입했던 회원 ID. 탈퇴한 회원을 포함하고, [memberId] 자신은 늘 들어 있다.
     * 하루 한도(다시 정리 · 메모 자동 분류 · 질문 · LLM 토큰)와 일주일 한도(링크 · 이미지 저장)를 세는 곳이 부른다. 탈퇴하고 같은 제공자 계정으로 다시 가입하면
     * 새 회원 ID 를 받으므로, 회원 ID 하나로 세면 한도가 다시 찬다.
     */
    fun sameAccountMemberIds(memberId: Long): Set<Long> = memberRepository.findSameAccountMemberIds(memberId) + memberId

    private fun nicknameOf(nickname: String?): String {
        val trimmed = nickname?.trim()
        return if (trimmed.isNullOrEmpty()) DEFAULT_NICKNAME else trimmed.take(Member.NICKNAME_MAX)
    }

    companion object {
        const val DEFAULT_NICKNAME = "회원"
    }
}
