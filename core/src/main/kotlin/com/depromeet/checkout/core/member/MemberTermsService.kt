package com.depromeet.checkout.core.member

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.common.error.CommonError
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Clock

/** 약관 동의·철회와 동의 상태, 내 정보. 다시 동의한 뒤 이어서 할 일([AiTransferConsentListener])을 부르는 곳은 여기뿐이다. */
@Service
class MemberTermsService(
    private val memberRepository: MemberRepository,
    private val aiTransferConsentListener: AiTransferConsentListener,
    private val clock: Clock,
) {
    /**
     * 약관에 동의한다. [shownVersions] 는 동의한 약관마다 화면에 보여 준 버전이다. 아직 동의하지 않은 필수 약관이 모두 있어야 한다.
     * 이미 동의한 약관과 지금 버전보다 옛 버전을 본 동의는 기록하지 않는다([Member.newTermsAgreements]). 옛 버전이어도 거절하지 않는다.
     * 동의 기록은 회원 행의 이력 뒤에 붙인다. 회원이 없으면(토큰은 유효하나 행이 없음) 로그인이 필요하다고 거절한다.
     *
     * 동의한 뒤 외부 AI 로 보낼 수 있는 회원이면(외부 AI 전송 다시 동의 등) [AiTransferConsentListener] 를 부른다.
     * 새 동의 기록이 없어도 부른다. 이어서 할 일은 동의 기록을 커밋한 뒤에 해야 하므로 트랜잭션을 걸지 않는다.
     * 동의 기록은 저장소 메서드 하나로 커밋한다.
     */
    fun agreeToTerms(memberId: Long, shownVersions: Map<TermsType, Int>) {
        val member = memberRepository.findMemberOrReject(memberId)
        val missing = member.missingRequiredTerms() - shownVersions.keys
        if (missing.isNotEmpty()) {
            throw AppException(
                AuthError.AUTH_REQUIRED_TERMS_NOT_AGREED,
                "memberId=$memberId, missing=${missing.joinToString(",")}",
            )
        }

        // 204 로 답하고 DB 에도 남지 않아, 동의 화면이 다시 뜨는 이유를 이 줄로만 알 수 있다. 이미 동의한 상태인 약관은 잃은 동의가 없어 뺀다.
        val agreed = member.agreedCurrentTerms()
        for ((type, version) in shownVersions) {
            if (version >= type.currentVersion || type in agreed) continue
            log.info("옛 버전의 약관을 본 동의라 기록하지 않는다: memberId={}, type={}, shownVersion={}", memberId, type, version)
        }

        val now = clock.instant()
        val agreements = member.newTermsAgreements(shownVersions, now)
        if (agreements.isNotEmpty()) memberRepository.appendTermsAgreements(memberId, agreements, now)

        // 새 기록이 없어도 부른다. 동의 기록을 커밋한 뒤 이어서 할 일이 실패했으면 다시 동의할 때 다시 해야 하기 때문이다.
        if (memberRepository.findById(memberId)?.isAiTransferAllowed() == true) {
            aiTransferConsentListener.onAiTransferAgreed(memberId)
        }
    }

    /** 내 정보(A-5). 로그인 방식은 연결을 끊지 않은 로그인 수단의 제공자다. */
    fun myInfo(memberId: Long): MyInfo {
        val member = memberRepository.findMemberOrReject(memberId)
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
        memberRepository.findMemberOrReject(memberId).termsAgreementStatuses()

    /**
     * 약관 동의를 철회한다(A-7). 철회할 수 있는 것은 외부 AI 전송 동의뿐이고, 다른 종류는 400 으로 거절한다.
     * 이미 철회한 상태면 기록하지 않는다. 다시 동의는 [agreeToTerms] 로 받는다.
     */
    fun withdrawTerms(memberId: Long, type: TermsType) {
        if (!type.withdrawable) {
            throw AppException(CommonError.INVALID_INPUT, "철회할 수 없는 약관이다: memberId=$memberId, type=$type")
        }
        val now = clock.instant()
        val withdrawal = memberRepository.findMemberOrReject(memberId).newTermsWithdrawal(type, now) ?: return
        memberRepository.appendTermsAgreements(memberId, listOf(withdrawal), now)
    }

    companion object {
        private val log = LoggerFactory.getLogger(MemberTermsService::class.java)
    }
}
