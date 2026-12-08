package com.depromeet.checkout.core.member

import java.time.Instant

/**
 * 내 정보(spec be/api-auth.md A-5). [termsAgreementRequired] 는 로그인 응답과 같은 기준이고,
 * [aiTransferAgreed] 는 외부 AI 전송에 동의한 상태인지다([Member.aiTransferAgreed]).
 * [termsAgreementRequired] 가 거짓인데 [aiTransferAgreed] 가 거짓이면 철회한 회원이다.
 */
data class MyInfo(
    val memberId: Long,
    val nickname: String,
    val loginProvider: AuthProvider,
    /** 가린 이메일([maskEmail]). 제공자가 주지 않았으면 null. */
    val email: String?,
    val joinedAt: Instant,
    val termsAgreementRequired: Boolean,
    val aiTransferAgreed: Boolean,
) {
    companion object {
        private const val VISIBLE = 2

        /** `@` 앞을 두 글자만 남기고 `****` 로 가린다(spec 4절 8번 제안). 원본 이메일은 응답에 싣지 않는다. */
        fun maskEmail(email: String): String {
            val at = email.lastIndexOf('@')
            val local = if (at < 0) email else email.substring(0, at)
            val domain = if (at < 0) "" else email.substring(at)
            return local.take(VISIBLE) + "****" + domain
        }
    }
}

/** 약관 한 종류의 동의 상태(spec be/api-auth.md A-6). [agreedAt] 은 지금 버전에 마지막으로 동의한 시각이다. */
data class TermsAgreementStatus(
    val type: TermsType,
    val required: Boolean,
    val version: String,
    val agreed: Boolean,
    val agreedAt: Instant?,
)
