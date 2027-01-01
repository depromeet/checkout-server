package com.depromeet.checkout.api.web.member

import com.depromeet.checkout.core.auth.WithdrawalReason
import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.common.error.CommonError
import com.depromeet.checkout.core.member.AuthProvider
import com.depromeet.checkout.core.member.MyInfo
import com.depromeet.checkout.core.member.TermsAgreementStatus
import com.depromeet.checkout.core.member.TermsType
import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.NotEmpty
import java.time.Instant

data class TermsAgreementRequest(
    @Schema(description = "동의한 약관 종류. 아직 동의하지 않은 필수 약관이 모두 있어야 한다")
    @NotEmpty
    val termsTypes: Set<TermsType>,
    @Schema(
        description = "약관마다 화면에 보여 준 버전(1~9자리 숫자 문자열). A-6 의 version 이 아니라 화면이 보여 준 전문의 버전을 보낸다. " +
            "versions 가 없거나 약관이 빠지면 버전 1 로 본다. 값이 null 이면 400 이다",
        example = """{"AI_TRANSFER": "1"}""",
    )
    val versions: Map<TermsType, String?>? = null,
) {
    /** 동의한 약관마다 화면에 보여 준 버전. 버전이 숫자가 아니면 400 으로 거절한다. */
    fun shownVersions(): Map<TermsType, Int> {
        val sent = versions.orEmpty().mapValues { (type, version) -> parseVersion(type, version) }
        return termsTypes.associateWith { sent[it] ?: UNSENT_VERSION }
    }

    private fun parseVersion(type: TermsType, version: String?): Int = version?.takeIf(VERSION_FORMAT::matches)?.toInt()
        ?: throw AppException(
            CommonError.INVALID_INPUT,
            "약관 버전이 숫자가 아니다: type=$type, length=${version?.length}",
        )

    companion object {
        /** 버전을 보내지 않는 옛 웹 · 앱이 보여 주는 전문의 버전. 지금 버전을 올려도 바꾸지 않는다. */
        private const val UNSENT_VERSION = 1

        /** [Int] 로 읽을 수 있는 길이까지만 받는다. */
        private val VERSION_FORMAT = Regex("[0-9]{1,9}")
    }
}

data class MyInfoResponse(
    val memberId: Long,
    @Schema(description = "카카오 닉네임이나 애플이 준 이름. 없으면 기본 닉네임")
    val nickname: String,
    @Schema(description = "로그인 방식. KAKAO 또는 APPLE")
    val loginProvider: AuthProvider,
    @Schema(
        description = "가린 이메일(@ 앞 두 글자만 남김). 로그인 제공자가 주지 않았으면 null. 애플은 가린(릴레이) 주소일 수 있다",
        example = "hy****@kakao.com",
    )
    val email: String?,
    @Schema(description = "가입 시각")
    val joinedAt: Instant,
    @Schema(description = "로그인 응답과 같은 뜻. 참이면 약관 동의 화면을 띄운다. 외부 AI 전송 동의를 철회한 것만으로는 참이 되지 않는다")
    val termsAgreementRequired: Boolean,
    @Schema(description = "외부 AI 전송에 동의한 상태인지. termsAgreementRequired 가 거짓인데 이 값이 거짓이면 철회한 회원이다")
    val aiTransferAgreed: Boolean,
) {
    companion object {
        fun from(info: MyInfo) = MyInfoResponse(
            memberId = info.memberId,
            nickname = info.nickname,
            loginProvider = info.loginProvider,
            email = info.email,
            joinedAt = info.joinedAt,
            termsAgreementRequired = info.termsAgreementRequired,
            aiTransferAgreed = info.aiTransferAgreed,
        )
    }
}

data class TermsAgreementStatusesResponse(val agreements: List<TermsAgreementStatusResponse>) {
    companion object {
        fun from(statuses: List<TermsAgreementStatus>) =
            TermsAgreementStatusesResponse(statuses.map(TermsAgreementStatusResponse::from))
    }
}

data class TermsAgreementStatusResponse(
    val type: TermsType,
    @Schema(description = "가입할 때 필수로 받는 약관인지")
    val required: Boolean,
    @Schema(description = "지금 받는 약관 버전")
    val version: String,
    @Schema(description = "지금 버전 이상에 동의한 상태인지. 동의 기록이 없거나 철회했으면 거짓이다")
    val agreed: Boolean,
    @Schema(description = "지금 버전 이상에 마지막으로 동의한 시각. 동의 기록이 없으면 null")
    val agreedAt: Instant?,
) {
    companion object {
        fun from(status: TermsAgreementStatus) = TermsAgreementStatusResponse(
            type = status.type,
            required = status.required,
            version = status.version.toString(),
            agreed = status.agreed,
            agreedAt = status.agreedAt,
        )
    }
}

data class WithdrawalRequest(
    @Schema(
        description = "탈퇴 사유. 하나 이상 고른다. ITEMS_POORLY_ORGANIZED(담아둔 정보가 잘 정리되지 않아요), " +
            "CHAT_HARD_TO_FIND(채팅으로 원하는 정보를 찾기 어려워요), ANSWER_INACCURATE(찾은 답변이 정확하지 않아요), " +
            "USE_LESS_THAN_EXPECTED(생각보다 자주 쓰지 않게 돼요), USING_OTHER_SERVICE(다른 서비스를 쓰고 있어요), OTHER(기타)",
    )
    @NotEmpty
    val reasons: Set<WithdrawalReason>,
)
