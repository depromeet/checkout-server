package com.depromeet.checkout.core.member

import java.time.Instant

/**
 * 약관 한 종류의 한 버전에 동의하거나 철회한 기록 하나. 회원([Member.termsAgreements])에 쌓기만 하고, 고치거나 지우지 않는다.
 * 종류·버전마다 마지막 기록이 지금 상태다.
 */
data class TermsAgreement(
    val type: TermsType,
    val version: String,
    val action: TermsAction,
    /** 동의하거나 철회한 시각. */
    val at: Instant,
) {
    init {
        require(version.isNotBlank() && version.length <= VERSION_MAX) { "약관 버전은 1~${VERSION_MAX}자다" }
    }

    companion object {
        const val VERSION_MAX = 20
    }
}

/** 철회는 [TermsType.withdrawable] 인 약관만 한다. */
enum class TermsAction { AGREED, WITHDRAWN }

/** 약관 종류와 지금 받는 버전. 가입할 때 필수 약관에 모두 동의해야 한다(PRD COMMON-03). */
enum class TermsType(val required: Boolean, val currentVersion: String, val withdrawable: Boolean = false) {
    SERVICE(required = true, currentVersion = "1"),
    PRIVACY(required = true, currentVersion = "1"),

    /**
     * 외부 AI 전송 동의(PRD COMMON-03). 가입할 때 필수로 받고, 동의 기록이 없으면 동의하지 않은 것이다.
     * 철회할 수 있고, 철회한 회원은 가입이 끝난 회원이며 외부 AI 로 보내는 일만 막는다([Member.canSendToExternalAi]).
     */
    AI_TRANSFER(required = true, currentVersion = "1", withdrawable = true),
}
