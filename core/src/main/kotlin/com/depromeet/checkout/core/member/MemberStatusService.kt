package com.depromeet.checkout.core.member

import com.depromeet.checkout.core.common.error.AppException
import org.springframework.stereotype.Service

/**
 * 요청한 회원이 활성 회원인지 확인한다. api 의 인증 필터가 인증된 요청마다 부른다.
 * 탈퇴하면 이미 발급한 액세스 토큰도 바로 쓸 수 없게 하려는 것이다(PRD COMMON-04).
 *
 * 요청마다 부르므로 [AuthService] · [MemberTermsService] 와 나눠 회원 저장소만 의존한다. 이유는 docs/architecture.md 7장 "회원 구현 규칙".
 */
@Service
class MemberStatusService(private val memberRepository: MemberRepository) {
    /**
     * 탈퇴했거나 회원 행이 없으면(토큰은 유효하나 행이 없음) 로그인이 필요하다고 거절한다.
     * 활성 회원이면 가입을 마쳤는지(남은 필수 약관 동의가 없는지)를 함께 돌려준다. 이미 읽은 회원 행으로 정해 따로 조회하지 않는다.
     */
    fun requireActive(memberId: Long): ActiveMember {
        val member = memberRepository.findById(memberId)
            ?: throw AppException(AuthError.AUTH_UNAUTHORIZED, "회원이 없다 memberId=$memberId")
        if (member.status != MemberStatus.ACTIVE) {
            throw AppException(AuthError.AUTH_UNAUTHORIZED, "탈퇴한 회원의 액세스 토큰 memberId=$memberId")
        }
        return ActiveMember(memberId, signupCompleted = member.missingRequiredTerms().isEmpty())
    }
}

/** 인증된 요청의 활성 회원. [signupCompleted] 가 거짓이면 필수 약관 동의가 남아 가입을 마치지 않았다. */
data class ActiveMember(val memberId: Long, val signupCompleted: Boolean)
