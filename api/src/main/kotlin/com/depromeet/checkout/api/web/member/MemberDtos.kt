package com.depromeet.checkout.api.web.member

import com.depromeet.checkout.core.auth.WithdrawalReason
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
)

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
    @Schema(description = "지금 버전에 동의한 상태인지. 동의 기록이 없거나 철회했으면 거짓이다")
    val agreed: Boolean,
    @Schema(description = "지금 버전에 마지막으로 동의한 시각. 동의 기록이 없으면 null")
    val agreedAt: Instant?,
) {
    companion object {
        fun from(status: TermsAgreementStatus) = TermsAgreementStatusResponse(
            type = status.type,
            required = status.required,
            version = status.version,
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
