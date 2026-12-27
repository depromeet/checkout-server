package com.depromeet.checkout.core.auth

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.common.error.CommonError
import com.depromeet.checkout.core.common.error.withoutForeignMessages
import com.depromeet.checkout.core.member.AuthError
import com.depromeet.checkout.core.member.AuthProvider
import com.depromeet.checkout.core.member.Member
import com.depromeet.checkout.core.member.MemberAccountService
import com.depromeet.checkout.core.member.MemberCredential
import com.depromeet.checkout.core.member.MemberRepository
import com.depromeet.checkout.core.member.MemberStatus
import com.depromeet.checkout.core.member.SignUpResult
import com.depromeet.checkout.core.member.findMemberOrReject
import com.depromeet.checkout.core.metric.BehaviorEventName
import com.depromeet.checkout.core.metric.BehaviorEventService
import com.depromeet.checkout.core.metric.WithdrawalReasonService
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Clock

/** 소셜 로그인과 가입, 탈퇴, 애플 서버 알림. 로그인 제공자([OAuthClient])를 아는 곳이다. 토큰은 [TokenService] 에 맡긴다. */
@Service
class AuthService(
    oauthClients: List<OAuthClient>,
    private val memberRepository: MemberRepository,
    private val memberAccountService: MemberAccountService,
    private val tokenService: TokenService,
    private val clock: Clock,
    private val behaviorEventService: BehaviorEventService,
    private val withdrawalReasonService: WithdrawalReasonService,
    private val memberWithdrawalService: MemberWithdrawalService,
) {
    private val oauthClients: Map<AuthProvider, OAuthClient> = oauthClients.associateBy { it.provider }

    /**
     * 제공자 로그인 화면에서 받아 온 값([authorization])으로 로그인한다. 처음 보는 제공자 계정이면 가입시킨다.
     * 제공자 호출이 있어 트랜잭션을 걸지 않는다. 가입은 [MemberAccountService.signUp] 이 한 번에 커밋한다.
     * 같은 제공자 계정의 첫 로그인이 동시에 와서 가입이 겹치면, 늦은 쪽은 먼저 가입한 회원으로 로그인하고 새 회원이 아니다.
     * 제공자가 연결 끊기용 토큰을 주면(애플) 로그인할 때마다 새것으로 덮어쓴다. 저장이 실패하면 우리 토큰을 주지 않고 실패하고, 다시 로그인하면 채워진다.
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
        val oauthToken = user.oauthToken
        if (oauthToken != null && !memberAccountService.saveOAuthToken(memberId, user.provider, oauthToken)) {
            throw AppException(AuthError.AUTH_UNAUTHORIZED, "로그인하는 사이 탈퇴해 제공자 토큰을 저장하지 못했다: memberId=$memberId")
        }
        return LoginResult(
            memberId = memberId,
            newMember = signUp is SignUpResult.SignedUp,
            termsAgreementRequired = member.missingRequiredTerms().isNotEmpty(),
            tokens = tokenService.issue(memberId),
        )
    }

    /**
     * 애플 서버 알림을 처리한다. [payload] 는 애플이 서명한 JWT 다.
     * 사용자가 애플에서 우리 앱 연결만 끊었으면 끊기 전에 한 로그인을 모든 기기에서 지운다. 다시 로그인해 이어 쓸 수 있어 탈퇴시키지 않는다.
     * 알림이 늦게 오거나 다시 와도 끊은 뒤에 새로 한 로그인은 남긴다. 끊은 시각을 알 수 없으면 모두 지운다.
     * 애플 계정을 지웠으면 다시 로그인할 방법이 없어 탈퇴시킨다([withdrawByAppleAccountDeletion]). 탈퇴했거나 모르는 사용자의 알림은 무시한다.
     * 우리가 탈퇴 때 연결을 끊어도 애플이 알림을 보내고, 같은 알림이 여러 번 올 수 있어 몇 번 와도 결과가 같다.
     */
    fun receiveAppleNotification(payload: String) {
        val notification = appleClient().readNotification(payload)
        val memberId = memberRepository.findActiveCredential(AuthProvider.APPLE, notification.providerUserId)?.memberId
        if (memberId != null && notification.type == AppleNotificationType.CONSENT_REVOKED) {
            val occurredAt = notification.occurredAt
            val deleted = if (occurredAt == null) {
                tokenService.logoutAll(memberId)
            } else {
                tokenService.logoutStartedBefore(memberId, occurredAt)
            }
            log.info("애플 알림으로 회원을 로그아웃시켰다: vendorType={}, memberId={}, count={}", notification.type, memberId, deleted)
            return
        }
        if (memberId != null &&
            notification.type == AppleNotificationType.ACCOUNT_DELETED &&
            withdrawByAppleAccountDeletion(memberId)
        ) {
            log.info("애플 알림으로 회원을 탈퇴시켰다: vendorType={}, memberId={}", notification.type, memberId)
            return
        }
        log.info("애플 알림을 받았지만 바꿀 것이 없어 넘어간다: vendorType={}, memberId={}", notification.type, memberId)
    }

    /**
     * 애플 계정을 지운 회원을 탈퇴시키고 참을 돌려준다. 그사이 이미 탈퇴했으면 아무것도 바꾸지 않고 거짓이다.
     * 애플 계정이 없어져 끊을 연결이 없으므로 애플을 부르지 않고 저장한 애플 토큰을 지운다. 사용자가 고른 탈퇴 사유가 없어 사유는 남기지 않는다.
     */
    private fun withdrawByAppleAccountDeletion(memberId: Long): Boolean {
        val member = findCredentialMember(memberId)
        if (member.status != MemberStatus.ACTIVE) return false
        if (!memberWithdrawalService.withdraw(member.withdraw(clock.instant()))) return false
        behaviorEventService.record(BehaviorEventName.MEMBER_WITHDRAWN, memberId, emptyMap())
        return true
    }

    /**
     * 탈퇴한다(A-8). 제공자 연결을 끊고, 회원을 탈퇴 상태로 바꾸며 로그인 수단을 끊고, 회원의 리프레시 토큰을 모두 지운다.
     * 데이터는 지우지 않고 보관한다. 30일이 지나면 예약 작업이 지운다(PRD COMMON-04, `WithdrawnMemberCleanupService`). 끊은 제공자 계정으로 다시 로그인하면 새 회원이 된다.
     *
     * 제공자 호출이 있어 트랜잭션을 걸지 않는다. 카카오 연결 끊기가 실패하면 아무것도 바꾸지 않고 실패해 다시 요청할 수 있다.
     * 애플은 연결 끊기가 실패해도 탈퇴시키고, 나중에 끊을 수 있게 애플 토큰을 남긴다([unlinkOrKeepToken]). 30일 뒤 위 예약 작업이 함께 지운다.
     * 그다음 회원 · 로그인 수단 · 리프레시 토큰은 [MemberWithdrawalService] 가 한 트랜잭션으로 커밋한다. 저장이 실패하면 모두 되돌아가고,
     * 다시 요청할 때 제공자가 이미 끊긴 계정으로 답하면 구현은 이를 성공으로 본다.
     * 같은 회원의 탈퇴가 동시에 오면 회원 행의 조건부 갱신으로 하나만 저장하고, 늦은 쪽은 이벤트와 사유 없이 성공으로 끝낸다.
     * 탈퇴 이벤트와 사유는 커밋 뒤에 남기고, 남기지 못해도 탈퇴는 성공이다. 사유는 회원과 연결하지 않고 따로 남긴다([WithdrawalReasonService]).
     */
    fun withdraw(memberId: Long, reasons: Set<WithdrawalReason>) {
        if (reasons.isEmpty()) throw AppException(CommonError.INVALID_INPUT, "탈퇴 사유가 없다: memberId=$memberId")
        val member = memberRepository.findMemberOrReject(memberId)
        if (member.status != MemberStatus.ACTIVE) {
            throw AppException(AuthError.AUTH_UNAUTHORIZED, "이미 탈퇴한 회원이다: memberId=$memberId")
        }

        val credentials = memberRepository.findCredentials(memberId).filter { it.revokedAt == null }
        val unlinked = credentials.map(::unlinkOrKeepToken).all { it }
        val withdrawnAt = clock.instant()
        if (!memberWithdrawalService.withdraw(member.withdraw(withdrawnAt), keepOAuthToken = !unlinked)) return
        behaviorEventService.record(BehaviorEventName.MEMBER_WITHDRAWN, memberId, emptyMap())
        withdrawalReasonService.record(WithdrawalReason.entries.filter { it in reasons }.map { it.name }, withdrawnAt)
    }

    /**
     * 제공자 연결을 끊고 참을 돌려준다. 애플이 실패하면 던지지 않고 거짓이다. 애플 문제로 탈퇴를 못 하게 두지 않으려는 것이다.
     * 탈퇴가 성공으로 끝나 API 실패 로그가 남지 않으므로 여기서 남긴다. 다시 끊어야 하는 일이라 호출 한도 초과도 ERROR 다.
     */
    private fun unlinkOrKeepToken(credential: MemberCredential): Boolean {
        val client = checkNotNull(oauthClients[credential.provider]) { "로그인 제공자 구현이 없다: ${credential.provider}" }
        try {
            client.unlink(credential)
            return true
        } catch (e: AppException) {
            if (credential.provider != AuthProvider.APPLE) throw e
            // 문구와 detail 은 외부 API 실패 대시보드가 찾는다(logging.md).
            log.error(
                "[{}] 애플 연결을 끊지 못했지만 탈퇴는 계속한다: memberId={}, detail={}",
                e.errorCode.name,
                credential.memberId,
                e.detail,
                e.withoutForeignMessages(),
            )
            return false
        }
    }

    private fun appleClient(): AppleLoginClient =
        checkNotNull(oauthClients[AuthProvider.APPLE] as? AppleLoginClient) { "로그인 제공자 구현이 없다: APPLE" }

    private fun signUp(user: OAuthUser): SignUpResult =
        memberAccountService.signUp(user.provider, user.providerUserId, user.nickname, user.email, clock.instant())

    private fun findCredentialMember(memberId: Long): Member =
        checkNotNull(memberRepository.findById(memberId)) { "로그인 수단의 회원이 없다: $memberId" }

    companion object {
        private val log = LoggerFactory.getLogger(AuthService::class.java)
    }
}
