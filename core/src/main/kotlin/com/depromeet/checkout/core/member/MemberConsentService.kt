package com.depromeet.checkout.core.member

import org.springframework.stereotype.Service
import java.time.Instant

/**
 * 외부 AI 로 보내도 되는지 확인한다. 기준은 [Member.isAiTransferAllowed] 하나다.
 *
 * 저장물 서비스 · 정리 작업 · 채팅이 부르므로 회원 저장소 말고는 의존하지 않는다. 다시 동의할 때 정리를 이어 가는
 * [MemberTermsService] 는 실행할 때 저장물 서비스를 부르고([AiTransferConsentListener]), 저장물 서비스와 정리 작업은 이 서비스를 의존해 서로 돌지 않는다.
 */
@Service
class MemberConsentService(private val memberRepository: MemberRepository) {
    /**
     * 외부 AI 로 보내는 API 가 처음에, 채팅 답변이 질문을 보내기 전에 부르는 검사. 보낼 수 없는 회원이면 403 [AuthError.AUTH_TERMS_AGREEMENT_REQUIRED] 로 거절한다.
     * 회원이 없으면(토큰은 유효하나 행이 없음) 로그인이 필요하다고 거절한다.
     */
    fun requireAiTransferAllowed(memberId: Long) {
        memberRepository.findMemberOrReject(memberId).requireAiTransferAllowed()
    }

    /**
     * [requireAiTransferAllowed] 와 같은 기준이지만 회원 행을 잠그고(`for update`) 읽는다. 바깥 트랜잭션 안에서 부른다.
     * 잠금은 그 트랜잭션이 끝날 때까지 이어진다. 뒤 판정(철회 이력, 마지막 분류 시각)에 쓰도록 잠그고 읽은 회원을 돌려준다.
     */
    fun requireAiTransferAllowedLocked(memberId: Long): Member =
        memberRepository.lockMemberOrReject(memberId).also { it.requireAiTransferAllowed() }

    /** 외부 AI 를 부르기 전(워커), 또는 정리 상태를 보여 주기 전에 확인한다. 회원이 없으면 거짓이다. */
    fun isAiTransferAllowed(memberId: Long): Boolean =
        memberRepository.findById(memberId)?.isAiTransferAllowed() ?: false

    /** [from] 부터 [until] 전까지(null 이면 지금까지) 외부 AI 전송 동의를 유지했는지([Member.keptAiTransferConsent]). 회원이 없으면 거짓이다. */
    fun keptAiTransferConsent(memberId: Long, from: Instant, until: Instant?): Boolean =
        memberRepository.findById(memberId)?.keptAiTransferConsent(from, until) ?: false

    /**
     * [isAiTransferAllowed] 와 같은 기준이지만 회원 행을 잠그고(`for update`) 읽는다. 바깥 트랜잭션 안에서 부른다.
     * 약관 동의 기록(회원 행 UPDATE)은 이 트랜잭션이 끝날 때까지 기다리므로, 동의와 엇갈려도 둘 중 하나가 상대의 결과를 본다.
     */
    fun isAiTransferAllowedLocked(memberId: Long): Boolean =
        memberRepository.lockById(memberId)?.isAiTransferAllowed() ?: false
}
