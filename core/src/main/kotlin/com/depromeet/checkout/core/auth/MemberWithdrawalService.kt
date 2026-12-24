package com.depromeet.checkout.core.auth

import com.depromeet.checkout.core.member.Member
import com.depromeet.checkout.core.member.MemberAccountService
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * 탈퇴를 저장한다. 회원 상태 · 로그인 수단 끊기([MemberAccountService.withdraw])와 리프레시 토큰 삭제를 한 트랜잭션으로 커밋한다.
 *
 * [AuthService.withdraw] 는 카카오 · 애플 연결 끊기(외부 호출)를 트랜잭션 밖에서 먼저 부르고 이 서비스를 부른다.
 * 같은 빈 안에서 부르면 `@Transactional` 이 걸리지 않아 나눴다. 이유는 docs/architecture.md 7장 "회원 구현 규칙".
 */
@Service
class MemberWithdrawalService(
    private val memberAccountService: MemberAccountService,
    private val refreshTokenRepository: RefreshTokenRepository,
) {
    /**
     * [withdrawn] 은 [Member.withdraw] 의 결과다. 회원이 아직 활성일 때만 저장하고 회원의 리프레시 토큰을 모두 지운 뒤 참을 돌려준다.
     * 같은 회원의 탈퇴가 먼저 끝났으면 아무것도 바꾸지 않고 거짓이다. 토큰 삭제가 실패하면 탈퇴 저장도 함께 되돌린다.
     * 제공자 연결을 끊지 못했으면 [keepOAuthToken] 을 참으로 넘겨, 나중에 끊을 때 쓸 제공자 토큰을 남긴다.
     */
    @Transactional
    fun withdraw(withdrawn: Member, keepOAuthToken: Boolean = false): Boolean {
        if (!memberAccountService.withdraw(withdrawn, keepOAuthToken)) return false
        refreshTokenRepository.deleteAllByMemberId(withdrawn.id!!)
        return true
    }
}
