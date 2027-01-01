package com.depromeet.checkout.core.member

import com.depromeet.checkout.core.common.error.AppException
import java.time.Instant

/**
 * 회원. 탈퇴해도 행을 바로 지우지 않고, 30일이 지나면 지운다([WithdrawnMemberCleanupService]).
 * [termsAgreements] 는 약관 동의·철회 이력이고 쌓기만 한다. 더할 때는 [MemberRepository.appendTermsAgreements] 로 뒤에 붙인다.
 */
data class Member(
    val id: Long?,
    val nickname: String,
    val email: String?,
    val acquisitionChannel: String?,
    val status: MemberStatus,
    val createdAt: Instant,
    val updatedAt: Instant,
    val withdrawnAt: Instant?,
    val termsAgreements: List<TermsAgreement>,
) {
    init {
        require(nickname.isNotBlank() && nickname.length <= NICKNAME_MAX) { "닉네임은 1~${NICKNAME_MAX}자다" }
        require(email == null || email.length <= EMAIL_MAX) { "이메일은 ${EMAIL_MAX}자 이하다" }
        require(acquisitionChannel == null || acquisitionChannel.length <= CHANNEL_MAX) {
            "가입 경로는 ${CHANNEL_MAX}자 이하다"
        }
        require((status == MemberStatus.WITHDRAWN) == (withdrawnAt != null)) { "탈퇴 회원만 탈퇴 시각이 있다" }
    }

    /** 지금 받는 버전 이상에 동의한 상태인 약관([isAgreedTo]). 예전 버전 동의는 세지 않는다. */
    fun agreedCurrentTerms(): Set<TermsType> = TermsType.entries.filter { type ->
        termsAgreements.filter { it.type == type }.isAgreedTo(type.currentVersion)
    }.toSet()

    /**
     * 가입을 끝내려면 동의해야 하는 필수 약관. 지금 버전 이상에 동의하지 않은 필수 약관에서 철회한 약관([withdrawnTerms])을 뺀다.
     * 철회한 회원은 가입이 끝난 회원이라 약관 화면을 다시 띄우지 않는다(PRD COMMON-03).
     */
    fun missingRequiredTerms(): Set<TermsType> =
        TermsType.entries.filter { it.required }.toSet() - agreedCurrentTerms() - withdrawnTerms()

    /**
     * 동의했다가 철회한 상태인 약관. 버전과 관계없이 그 종류의 마지막 기록이 철회이고, 동의한 기록이 있어야 한다.
     * 동의한 적 없이 철회 기록만 있으면 철회가 아니라 동의하지 않은 것이다.
     */
    private fun withdrawnTerms(): Set<TermsType> = TermsType.entries.filter { type ->
        val records = termsAgreements.filter { it.type == type }
        type.withdrawable &&
            records.lastOrNull()?.action == TermsAction.WITHDRAWN &&
            records.any { it.action == TermsAction.AGREED }
    }.toSet()

    /**
     * 외부 AI(LLM)로 회원의 정보를 보내도 되는지. 활성 회원이고, 가입에 필요한 필수 약관에 모두 동의했고, 외부 AI 전송에 동의한 상태여야 한다.
     * 외부 AI 로 보내는 API 와 워커가 같은 기준으로 쓴다.
     */
    fun isAiTransferAllowed(): Boolean = aiTransferRefusalReason() == null

    /**
     * 외부 AI 로 보낼 수 없는 이유. 보낼 수 있으면 null 이다. [isAiTransferAllowed] 의 조건을 앞에서부터 본다.
     * 남은 필수 약관이 없는데 외부 AI 전송 동의 상태가 아니면 철회한 것이다. 외부 AI 전송 동의는 필수 약관이라
     * 동의한 적이 없으면 [missingRequiredTerms] 에 남기 때문이다.
     */
    fun aiTransferRefusalReason(): AiTransferRefusalReason? = when {
        status != MemberStatus.ACTIVE -> AiTransferRefusalReason.MEMBER_NOT_ACTIVE
        missingRequiredTerms().isNotEmpty() -> AiTransferRefusalReason.REQUIRED_TERMS_MISSING
        !aiTransferAgreed() -> AiTransferRefusalReason.AI_TRANSFER_WITHDRAWN
        else -> null
    }

    /**
     * 외부 AI 로 보낼 수 없으면 403 [AuthError.AUTH_TERMS_AGREEMENT_REQUIRED] 로 거절한다. 외부 AI 로 보내는 API 가 같은 문구로 거절하도록 이곳에서만 만든다.
     * 로그에 남는 상세에는 이유와 남은 필수 약관을 담는다. 철회한 회원은 남은 필수 약관이 비어 있어 이유로 가른다.
     */
    fun requireAiTransferAllowed() {
        val reason = aiTransferRefusalReason() ?: return
        throw AppException(
            AuthError.AUTH_TERMS_AGREEMENT_REQUIRED,
            "외부 AI 로 보낼 수 없는 회원이다: memberId=$id, reason=$reason, missing=${missingRequiredTerms().joinToString(",")}",
        )
    }

    /**
     * 외부 AI 로 보낼 수 있게 된 시각의 상한. 지금 보낼 수 있으면 마지막 약관 동의 시각이고, 보낼 수 없으면 null 이다.
     * 보낼 수 있게 되는 것은 약관 동의(외부 AI 전송 · 필수 약관)를 기록할 때뿐이라 그 시각보다 늦지 않다.
     * 정리 5분 마감([com.depromeet.checkout.core.item.ProcessingDeadline])이 철회로 멈춘 동안을 세지 않으려고 쓴다.
     */
    fun aiTransferAllowedSince(): Instant? {
        if (!isAiTransferAllowed()) return null
        return termsAgreements.filter { it.action == TermsAction.AGREED }.maxOfOrNull { it.at }
    }

    /**
     * [from] 부터 [until] 전까지 외부 AI 전송 동의를 줄곧 유지했는지. [from] 에 동의한 상태였고 그사이 철회한 적이 없어야 한다.
     * [until] 이 null 이면 지금까지이고, 지금 외부 AI 로 보낼 수 있어야 한다([isAiTransferAllowed]).
     * 메모 자동 분류는 요청부터 끝날 때까지 한 번이라도 철회하면 다시 동의해도 결과 없이 끝난다(spec `be/api-collection.md` S-9).
     */
    fun keptAiTransferConsent(from: Instant, until: Instant?): Boolean {
        val records = termsAgreements.filter { it.type == TermsType.AI_TRANSFER }
        // [from] 의 상태는 그 시각까지(같은 시각 포함)의 마지막 기록이다. 그 뒤 [until] 전까지의 철회를 본다.
        if (records.lastOrNull { !it.at.isAfter(from) }?.action != TermsAction.AGREED) return false
        val withdrawnBetween = records.any {
            it.action == TermsAction.WITHDRAWN && it.at.isAfter(from) && (until == null || it.at.isBefore(until))
        }
        return !withdrawnBetween && (until != null || isAiTransferAllowed())
    }

    /**
     * [type] 을 철회할 때 이력에 더할 기록. 이미 철회한 상태이거나 동의한 적이 없으면 null 이다.
     * 철회할 수 없는 종류면 실패한다. 서비스가 먼저 걸러 400 으로 거절한다.
     */
    fun newTermsWithdrawal(type: TermsType, now: Instant): TermsAgreement? {
        require(type.withdrawable) { "철회할 수 없는 약관이다: $type" }
        if (termsAgreements.lastOrNull { it.type == type }?.action != TermsAction.AGREED) return null
        return TermsAgreement(type, type.currentVersion, TermsAction.WITHDRAWN, now)
    }

    /** 약관 종류마다 동의 상태. 동의 여부는 [agreedCurrentTerms], 동의 시각은 지금 버전 이상에 마지막으로 동의한 시각이다. */
    fun termsAgreementStatuses(): List<TermsAgreementStatus> {
        val agreed = agreedCurrentTerms()
        return TermsType.entries.map { type ->
            TermsAgreementStatus(
                type = type,
                required = type.required,
                version = type.currentVersion,
                agreed = type in agreed,
                agreedAt = termsAgreements.lastOrNull {
                    it.type == type && it.version >= type.currentVersion && it.action == TermsAction.AGREED
                }?.at,
            )
        }
    }

    /**
     * 외부 AI 전송 동의 상태(spec A-5 `aiTransferAgreed`, A-6 의 `AI_TRANSFER`). 지금 버전 이상에 동의한 상태일 때만 참이다.
     * 기록이 없거나(가입 전) 철회했으면 거짓이다. 둘은 [missingRequiredTerms] 로 나눈다. 외부 AI 로 보내도 되는지는 [isAiTransferAllowed] 로 판단한다.
     */
    fun aiTransferAgreed(): Boolean = TermsType.AI_TRANSFER in agreedCurrentTerms()

    /** 탈퇴한 회원. 활성 회원만 탈퇴할 수 있다. 데이터는 30일 보관한 뒤 지운다(PRD COMMON-04). */
    fun withdraw(now: Instant): Member {
        check(status == MemberStatus.ACTIVE) { "활성 회원만 탈퇴할 수 있다 id=$id status=$status" }
        return copy(status = MemberStatus.WITHDRAWN, withdrawnAt = now, updatedAt = now)
    }

    /**
     * 약관마다 화면에 보여 준 버전([shownVersions])에 동의할 때 이력에 더할 기록. 더할 것이 없으면 빈 목록이다.
     * 지금 버전보다 옛 버전은 새 전문을 보지 못한 동의라 뺀다. 그 버전 이상에 이미 동의한 상태인 종류도 뺀다.
     * 지금 버전보다 높으면 그 버전으로 기록한다. 새 전문을 넣은 웹이 서버보다 먼저 나갔을 때이고, 서버가 버전을 올린 뒤 다시 묻지 않는다.
     */
    fun newTermsAgreements(shownVersions: Map<TermsType, Int>, now: Instant): List<TermsAgreement> = shownVersions
        .filter { (type, version) ->
            version >= type.currentVersion && !termsAgreements.filter { it.type == type }.isAgreedTo(version)
        }
        .map { (type, version) -> TermsAgreement(type, version, TermsAction.AGREED, now) }

    companion object {
        const val NICKNAME_MAX = 30
        const val EMAIL_MAX = 320
        const val CHANNEL_MAX = 30

        fun create(nickname: String, email: String?, now: Instant): Member = Member(
            id = null,
            nickname = nickname,
            email = email,
            acquisitionChannel = null,
            status = MemberStatus.ACTIVE,
            createdAt = now,
            updatedAt = now,
            withdrawnAt = null,
            termsAgreements = emptyList(),
        )
    }
}

enum class MemberStatus { ACTIVE, WITHDRAWN }

/** 외부 AI 로 보낼 수 없는 이유([Member.aiTransferRefusalReason]). 로그로 원인을 가르는 데 쓴다. */
enum class AiTransferRefusalReason {
    /** 탈퇴 등으로 활성 회원이 아니다. */
    MEMBER_NOT_ACTIVE,

    /** 가입에 필요한 필수 약관 동의가 남았다(가입 미완료). */
    REQUIRED_TERMS_MISSING,

    /** 외부 AI 전송 동의를 철회했다. 가입은 끝난 회원이다. */
    AI_TRANSFER_WITHDRAWN,
}
