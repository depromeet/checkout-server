package com.depromeet.checkout.core.member

import java.time.Instant

/**
 * 약관 한 종류의 한 버전에 동의하거나 철회한 기록 하나. 회원([Member.termsAgreements])에 쌓기만 하고, 고치거나 지우지 않는다.
 * 지금 동의한 상태인지는 [isAgreedTo] 로 판정한다.
 */
data class TermsAgreement(
    val type: TermsType,
    /** 동의 기록은 회원이 본 화면의 버전, 철회 기록은 철회할 때의 지금 버전이다. */
    val version: Int,
    val action: TermsAction,
    /** 동의하거나 철회한 시각. */
    val at: Instant,
) {
    init {
        require(version >= 0) { "약관 버전은 0 이상이다" }
    }
}

/** 철회는 [TermsType.withdrawable] 인 약관만 한다. */
enum class TermsAction { AGREED, WITHDRAWN }

/** 약관 종류와 지금 받는 버전. 가입할 때 필수 약관에 모두 동의해야 한다(PRD COMMON-03). */
enum class TermsType(val required: Boolean, val currentVersion: Int, val withdrawable: Boolean = false) {
    SERVICE(required = true, currentVersion = 1),
    PRIVACY(required = true, currentVersion = 1),

    /**
     * 외부 AI 전송 동의(PRD COMMON-03). 가입할 때 필수로 받고, 동의 기록이 없으면 동의하지 않은 것이다.
     * 철회할 수 있고, 철회한 회원은 가입이 끝난 회원이며 외부 AI 로 보내는 일만 막는다([Member.isAiTransferAllowed]).
     */
    AI_TRANSFER(required = true, currentVersion = 1, withdrawable = true),
}

/**
 * 약관 한 종류의 이력에서 [version] 이상에 동의한 상태인지. 마지막 철회 뒤에 [version] 이상으로 동의한 기록이 있어야 한다.
 * 철회는 버전을 보지 않는다. 지금 버전보다 높은 버전에 동의했다가 철회하면 철회 기록의 버전이 더 낮아서, 버전을 맞춰 보면
 * 지금 버전을 올렸을 때 철회한 동의가 되살아난다.
 */
internal fun List<TermsAgreement>.isAgreedTo(version: Int): Boolean =
    takeLastWhile { it.action != TermsAction.WITHDRAWN }.any { it.version >= version }
