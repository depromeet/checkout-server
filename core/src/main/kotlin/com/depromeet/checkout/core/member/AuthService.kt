package com.depromeet.checkout.core.member

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.common.error.CommonError
import com.depromeet.checkout.core.metric.BehaviorEventName
import com.depromeet.checkout.core.metric.BehaviorEventService
import org.springframework.stereotype.Service
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.UUID

/** 소셜 로그인과 가입, 최초 로그인 약관 동의, 토큰 발급·재발급·로그아웃, 탈퇴. */
@Service
class AuthService(
    oauthClients: List<OAuthClient>,
    private val memberRepository: MemberRepository,
    private val refreshTokenRepository: RefreshTokenRepository,
    private val accessTokenIssuer: AccessTokenIssuer,
    private val settings: AuthSettings,
    private val aiTransferConsentListener: AiTransferConsentListener,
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
            // 로그인할 때마다 새 토큰 묶음을 시작한다.
            tokens = issueTokens(memberId, UUID.randomUUID(), clock.instant()),
        )
    }

    /**
     * 애플이 보낸 서버 알림을 처리한다. [payload] 는 애플이 서명한 JWT 다. 아직 구현하지 않아 모두 거절한다(#285).
     *
     * 구현할 때 지킬 것: 서명 검증과 알림 해석은 `infra/external/apple` 이 구현하는 경계 인터페이스에 두고, 여기서는 그 결과로 회원을 찾는다.
     * 연결 끊김 · 애플 계정 삭제면 그 회원의 리프레시 토큰을 지우고 탈퇴 처리는 하지 않는다.
     * 이메일 전달 변경은 기록만 한다. 탈퇴했거나 모르는 사용자면 아무것도 하지 않는다.
     */
    fun receiveAppleNotification(payload: String): Unit =
        throw AppException(AuthError.AUTH_PROVIDER_NOT_SUPPORTED, "애플 서버 알림을 아직 구현하지 않았다")

    /**
     * 약관에 동의한다. 아직 동의하지 않은 필수 약관이 [termsTypes] 에 모두 있어야 한다. 이미 동의한 약관은 다시 기록하지 않는다.
     * 동의 기록은 회원 행의 이력 뒤에 붙인다. 회원이 없으면(토큰은 유효하나 행이 없음) 로그인이 필요하다고 거절한다.
     *
     * 동의한 뒤 외부 AI 로 보낼 수 있는 회원이면(외부 AI 전송 다시 동의 등) [AiTransferConsentListener] 를 부른다.
     * 새 동의 기록이 없어도 부른다. 이어서 할 일은 동의 기록을 커밋한 뒤에 해야 하므로 트랜잭션을 걸지 않는다.
     * 동의 기록은 저장소 메서드 하나로 커밋한다.
     */
    fun agreeToTerms(memberId: Long, termsTypes: Set<TermsType>) {
        val member = memberRepository.findById(memberId)
            ?: throw AppException(AuthError.AUTH_UNAUTHORIZED, "약관 동의할 회원이 없다 memberId=$memberId")
        val missing = member.missingRequiredTerms() - termsTypes
        if (missing.isNotEmpty()) {
            throw AppException(AuthError.AUTH_REQUIRED_TERMS_NOT_AGREED, "memberId=$memberId missing=$missing")
        }

        val now = clock.instant()
        val agreements = member.newTermsAgreements(termsTypes, now)
        if (agreements.isNotEmpty()) memberRepository.appendTermsAgreements(memberId, agreements, now)

        // 새 기록이 없어도 부른다. 동의 기록을 커밋한 뒤 이어서 할 일이 실패했으면 다시 동의할 때 다시 해야 하기 때문이다.
        if (memberRepository.findById(memberId)?.isAiTransferAllowed() == true) {
            aiTransferConsentListener.onAiTransferAgreed(memberId)
        }
    }

    /** 내 정보(A-5). 로그인 방식은 연결을 끊지 않은 로그인 수단의 제공자다. */
    fun myInfo(memberId: Long): MyInfo {
        val member = findMember(memberId)
        val credentials = memberRepository.findCredentials(memberId)
        val credential = checkNotNull(
            credentials.firstOrNull { it.revokedAt == null } ?: credentials.maxByOrNull { it.createdAt },
        ) {
            "회원의 로그인 수단이 없다 memberId=$memberId"
        }
        return MyInfo(
            memberId = memberId,
            nickname = member.nickname,
            loginProvider = credential.provider,
            email = member.email?.let(MyInfo::maskEmail),
            joinedAt = member.createdAt,
            termsAgreementRequired = member.missingRequiredTerms().isNotEmpty(),
            aiTransferAgreed = member.aiTransferAgreed(),
        )
    }

    /** 약관 동의 상태(A-6). */
    fun termsAgreementStatuses(memberId: Long): List<TermsAgreementStatus> =
        findMember(memberId).termsAgreementStatuses()

    /**
     * 약관 동의를 철회한다(A-7). 철회할 수 있는 것은 외부 AI 전송 동의뿐이고, 다른 종류는 400 으로 거절한다.
     * 이미 철회한 상태면 기록하지 않는다. 다시 동의는 [agreeToTerms] 로 받는다.
     */
    fun withdrawTerms(memberId: Long, type: TermsType) {
        if (!type.withdrawable) {
            throw AppException(CommonError.INVALID_INPUT, "철회할 수 없는 약관 memberId=$memberId type=$type")
        }
        val now = clock.instant()
        val withdrawal = findMember(memberId).newTermsWithdrawal(type, now) ?: return
        memberRepository.appendTermsAgreements(memberId, listOf(withdrawal), now)
    }

    /**
     * 리프레시 토큰으로 새 토큰 쌍을 발급하고 쓴 토큰은 폐기한다(로테이션, revoked_at 기록). 새 토큰은 쓴 토큰의 묶음([RefreshToken.familyId])을 물려받는다.
     * 로테이션으로 폐기된 토큰이 다시 오면, 폐기된 지 유예 시간([AuthSettings.refreshTokenReuseGrace]) 안이면
     * 동시 재발급으로 보고 새 토큰 쌍을 주고, 지났으면 탈취로 보고 그 토큰의 로그인 묶음([RefreshToken.familyId]) 토큰을 모두 지운 뒤 거절한다.
     * 다른 로그인 묶음(다른 기기)은 그대로 둔다.
     * 로그아웃·탈취 감지로 지워진 토큰은 모르는 토큰과 같게 거절한다. 탈퇴한 회원이면 그 회원의 토큰을 모두 지우고 거절한다.
     *
     * 트랜잭션을 걸지 않는다. 탈취 감지의 일괄 삭제는 거절 예외와 함께 롤백되면 안 되므로 저장소 메서드가 각각 커밋한다.
     * 폐기 뒤 새 토큰 저장이 실패하면 사용자는 다시 로그인한다.
     */
    fun reissue(refreshToken: String): IssuedTokens {
        val now = clock.instant()
        val stored = refreshTokenRepository.findByTokenHash(hash(refreshToken)) ?: throw unknownRefreshToken()
        rejectIfWithdrawn(stored.memberId)
        if (stored.revokedAt != null) return reissueRotated(stored, now)
        rejectIfExpired(stored, now)
        // 같은 토큰으로 동시에 재발급하면 조건부 폐기가 하나만 통과시킨다. 진 쪽은 다시 읽어 로테이션된 토큰의 규칙을 적용한다.
        if (!refreshTokenRepository.revoke(stored.id!!, now)) {
            val current = refreshTokenRepository.findByTokenHash(stored.tokenHash) ?: throw unknownRefreshToken()
            return reissueRotated(current, now)
        }
        return issueTokens(stored.memberId, stored.familyId, now)
    }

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
        val member = findMember(memberId)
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

    /** 리프레시 토큰 행을 지운다. 모르는 토큰이어도 실패하지 않는다. 다른 기기의 토큰은 그대로 둔다. */
    fun logout(refreshToken: String) {
        val stored = refreshTokenRepository.findByTokenHash(hash(refreshToken)) ?: return
        refreshTokenRepository.delete(stored.id!!)
    }

    /** 만료된 리프레시 토큰 행을 지우고 지운 수를 돌려준다. 예약 작업이 하루 한 번 부른다. */
    fun deleteExpiredRefreshTokens(): Int = refreshTokenRepository.deleteExpired(clock.instant())

    /** 로테이션으로 이미 폐기된 토큰이 다시 왔다. */
    private fun reissueRotated(stored: RefreshToken, now: Instant): IssuedTokens {
        val revokedAt = checkNotNull(stored.revokedAt)
        if (now.isAfter(revokedAt.plus(settings.refreshTokenReuseGrace))) {
            val deleted = refreshTokenRepository.deleteAllByFamilyId(stored.familyId)
            // 폐기 뒤 지난 시간을 남겨 동시 재발급이 유예를 조금 넘긴 것인지, 오래된 토큰이 다시 온 것인지 가른다.
            val sinceRevoked = Duration.between(revokedAt, now)
            throw AppException(
                AuthError.AUTH_INVALID_REFRESH_TOKEN,
                "로테이션된 리프레시 토큰 재사용(탈취 감지) id=${stored.id} memberId=${stored.memberId}, " +
                    "폐기 뒤 ${sinceRevoked.seconds}초 지나 다시 옴(유예 ${settings.refreshTokenReuseGrace.seconds}초), " +
                    "같은 묶음 토큰 ${deleted}개 삭제",
            )
        }
        rejectIfExpired(stored, now)
        return issueTokens(stored.memberId, stored.familyId, now)
    }

    /** 토큰은 유효하나 회원 행이 없으면 로그인이 필요하다고 거절한다. */
    private fun findMember(memberId: Long): Member = memberRepository.findById(memberId)
        ?: throw AppException(AuthError.AUTH_UNAUTHORIZED, "회원이 없다 memberId=$memberId")

    /** 탈퇴 처리에서 토큰을 지우지 못했더라도 탈퇴한 회원에게 토큰을 주지 않는다. */
    private fun rejectIfWithdrawn(memberId: Long) {
        if (memberRepository.findById(memberId)?.status == MemberStatus.ACTIVE) return
        val deleted = refreshTokenRepository.deleteAllByMemberId(memberId)
        throw AppException(
            AuthError.AUTH_INVALID_REFRESH_TOKEN,
            "탈퇴했거나 없는 회원의 리프레시 토큰 memberId=$memberId, 토큰 ${deleted}개 삭제",
        )
    }

    private fun rejectIfExpired(stored: RefreshToken, now: Instant) {
        if (!now.isBefore(stored.expiresAt)) {
            throw AppException(AuthError.AUTH_INVALID_REFRESH_TOKEN, "만료된 리프레시 토큰 id=${stored.id}")
        }
    }

    private fun unknownRefreshToken() = AppException(AuthError.AUTH_INVALID_REFRESH_TOKEN, "모르는 리프레시 토큰(발급하지 않았거나 지워짐)")

    private fun issueTokens(memberId: Long, familyId: UUID, now: Instant): IssuedTokens {
        val accessToken = accessTokenIssuer.issue(memberId, now)
        val refreshToken = newRefreshToken()
        val stored = refreshTokenRepository.save(RefreshToken.create(memberId, hash(refreshToken), familyId, now))
        return IssuedTokens(accessToken.value, accessToken.expiresAt, refreshToken, stored.expiresAt)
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

    /** 추측할 수 없는 무작위 256비트. 서버가 DB 에서 찾아 확인하므로 서명하지 않는다. */
    private fun newRefreshToken(): String {
        val bytes = ByteArray(REFRESH_TOKEN_BYTES).also(secureRandom::nextBytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    /** 무작위 토큰이라 느린 해시(bcrypt 등)가 필요 없다. 같은 원문은 같은 해시가 나와 해시로 찾을 수 있다. */
    private fun hash(refreshToken: String): String =
        MessageDigest.getInstance("SHA-256").digest(refreshToken.toByteArray()).joinToString("") { "%02x".format(it) }

    companion object {
        const val DEFAULT_NICKNAME = "회원"
        private const val REFRESH_TOKEN_BYTES = 32
        private val secureRandom = SecureRandom()
    }
}
