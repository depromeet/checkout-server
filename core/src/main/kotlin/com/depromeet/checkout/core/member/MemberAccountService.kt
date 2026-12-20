package com.depromeet.checkout.core.member

import org.springframework.stereotype.Service

/**
 * 같은 제공자 계정으로 가입했던 회원을 찾는다. 하루 한도(저장 · 다시 정리 · 재분류 · 질문 · LLM 토큰)를 세는 곳이 부른다.
 * 탈퇴하고 같은 제공자 계정으로 다시 가입하면 새 회원 ID 를 받으므로, 회원 ID 하나로 세면 한도가 다시 찬다.
 *
 * 저장물 · 채팅 · LLM 이 부르므로 회원 저장소 말고는 의존하지 않는다. 이유는 docs/architecture.md 7장 "회원 구현 규칙".
 */
@Service
class MemberAccountService(private val memberRepository: MemberRepository) {
    /** [memberId] 와 같은 제공자 계정으로 가입했던 회원 ID. 탈퇴한 회원을 포함하고, [memberId] 자신은 늘 들어 있다. */
    fun sameAccountMemberIds(memberId: Long): Set<Long> = memberRepository.findSameAccountMemberIds(memberId) + memberId
}
