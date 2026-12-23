package com.depromeet.checkout.core.auth

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.common.error.CommonError
import com.depromeet.checkout.core.member.AuthError
import com.depromeet.checkout.core.member.AuthProvider
import com.depromeet.checkout.core.member.Member
import com.depromeet.checkout.core.member.MemberRepository
import com.depromeet.checkout.core.member.MemberStatus
import com.depromeet.checkout.core.member.SignUpResult
import com.depromeet.checkout.core.member.findMemberOrReject
import com.depromeet.checkout.core.metric.BehaviorEventName
import com.depromeet.checkout.core.metric.BehaviorEventService
import org.springframework.stereotype.Service
import java.time.Clock

/** 소셜 로그인과 가입, 탈퇴, 애플 서버 알림. 로그인 제공자([OAuthClient])를 아는 곳이다. 토큰은 [TokenService] 에 맡긴다. */
@Service
class AuthService(
    oauthClients: List<OAuthClient>,
    private val memberRepository: MemberRepository,
    private val tokenService: TokenService,
    private val clock: Clock,
    private val behaviorEventService: BehaviorEventService,
    private val memberWithdrawalService: MemberWithdrawalService,
) {
    private val oauthClients: Map<AuthProvider, OAuthClient> = oauthClients.associateBy { it.provider }

    /**
     * 제공자 로그인 화면에서 받아 온 값([authorization])으로 로그인한다. 처음 보는 제공자 계정이면 가입시킨다.
     * 제공자 호출이 있어 트랜잭션을 걸지 않는다. 가입은 저장소 메서드 하나([MemberRepository.signUp])로 커밋한다.
     * 같은 제공자 계정의 첫 로그인이 동시에 와서 가입이 겹치면, 늦은 쪽은 먼저 가입한 회원으로 로그인하고 새 회원이 아니다.
     */
    fun login(provider: AuthProvider, authorization: OAuthAuthorization): LoginResult {
        val client = checkNotNull(oauthClients[provider]) { "로그인 제공자 구현이 없다: $provider" }
        val user = client.fetchUser(authorization)

        val credential = memberRepository.findActiveCredential(user.provider, user.providerUserId)
        val signUp = if (credential == null) signUp(user) else null
        val member = when (signUp) {
            is SignUpResult.SignedUp -> signUp.member
            is SignUpResult.AlreadySignedUp -> findCredentialMember(signUp.memberId)
            null -> findCredentialMember(credential!!.memberId)
        }
        val memberId = member.id!!
        return LoginResult(
            memberId = memberId,
            newMember = signUp is SignUpResult.SignedUp,
            termsAgreementRequired = member.missingRequiredTerms().isNotEmpty(),
            tokens = tokenService.issue(memberId),
        )
    }

    /**
     * 애플이 보낸 서버 알림을 처리한다. [payload] 는 애플이 서명한 JWT 다. 아직 구현하지 않아 모두 거절한다(#285).
     *
     * 구현할 때 지킬 것: 서명 검증과 알림 해석은 `infra/external/apple` 이 구현하는 경계 인터페이스에 두고, 여기서는 그 결과로 회원을 찾는다.
     * 연결 끊김 · 애플 계정 삭제면 그 회원의 리프레시 토큰을 지우고([TokenService] 에 맡긴다) 탈퇴 처리는 하지 않는다.
     * 이메일 전달 변경은 기록만 한다. 탈퇴했거나 모르는 사용자면 아무것도 하지 않는다.
     */
    fun receiveAppleNotification(payload: String): Unit =
        throw AppException(AuthError.AUTH_PROVIDER_NOT_SUPPORTED, "애플 서버 알림을 아직 구현하지 않았다")

    /**
     * 탈퇴한다(A-8). 제공자 연결을 끊고, 회원을 탈퇴 상태로 바꾸며 로그인 수단을 끊고, 회원의 리프레시 토큰을 모두 지운다.
     * 데이터는 지우지 않고 보관한다(PRD COMMON-04, 30일 뒤 삭제는 후속). 끊은 제공자 계정으로 다시 로그인하면 새 회원이 된다.
     *
     * 제공자 호출이 있어 트랜잭션을 걸지 않는다. 연결 끊기가 실패하면 아무것도 바꾸지 않고 실패해 다시 요청할 수 있다.
     * 그다음 회원 · 로그인 수단 · 리프레시 토큰은 [MemberWithdrawalService] 가 한 트랜잭션으로 커밋한다. 저장이 실패하면 모두 되돌아가고,
     * 다시 요청할 때 제공자가 이미 끊긴 계정으로 답하면 구현은 이를 성공으로 본다.
     * 같은 회원의 탈퇴가 동시에 오면 회원 행의 조건부 갱신으로 하나만 저장하고, 늦은 쪽은 이벤트 없이 성공으로 끝낸다.
     * 사유 이벤트는 커밋 뒤에 남기고, 남기지 못해도 탈퇴는 성공이다([BehaviorEventService.record]).
     */
    fun withdraw(memberId: Long, reasons: Set<WithdrawalReason>) {
        if (reasons.isEmpty()) throw AppException(CommonError.INVALID_INPUT, "탈퇴 사유 없음 memberId=$memberId")
        val member = memberRepository.findMemberOrReject(memberId)
        if (member.status != MemberStatus.ACTIVE) {
            throw AppException(AuthError.AUTH_UNAUTHORIZED, "이미 탈퇴한 회원 memberId=$memberId")
        }

        memberRepository.findCredentials(memberId).filter { it.revokedAt == null }.forEach { credential ->
            val client = checkNotNull(oauthClients[credential.provider]) { "로그인 제공자 구현이 없다: ${credential.provider}" }
            client.unlink(credential)
        }
        if (!memberWithdrawalService.withdraw(member.withdraw(clock.instant()))) return
        behaviorEventService.record(
            BehaviorEventName.MEMBER_WITHDRAWN,
            memberId,
            mapOf("reasons" to WithdrawalReason.entries.filter { it in reasons }.map { it.name }),
        )
    }

    private fun signUp(user: OAuthUser): SignUpResult {
        val member = Member.create(nicknameOf(user), user.email, clock.instant())
        return memberRepository.signUp(member, user.provider, user.providerUserId)
    }

    private fun findCredentialMember(memberId: Long): Member =
        checkNotNull(memberRepository.findById(memberId)) { "로그인 수단의 회원이 없다: $memberId" }

    /** 제공자가 닉네임을 주지 않으면(동의 안 함) 기본 닉네임을 쓰고, 길면 자른다. */
    private fun nicknameOf(user: OAuthUser): String {
        val nickname = user.nickname?.trim()
        return if (nickname.isNullOrEmpty()) DEFAULT_NICKNAME else nickname.take(Member.NICKNAME_MAX)
    }

    companion object {
        const val DEFAULT_NICKNAME = "회원"
    }
}
