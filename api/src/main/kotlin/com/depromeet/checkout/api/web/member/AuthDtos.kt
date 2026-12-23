package com.depromeet.checkout.api.web.member

import com.depromeet.checkout.core.member.AuthProvider
import com.depromeet.checkout.core.member.IssuedTokens
import com.depromeet.checkout.core.member.LoginResult
import com.depromeet.checkout.core.member.MyInfo
import com.depromeet.checkout.core.member.TermsAgreementStatus
import com.depromeet.checkout.core.member.TermsType
import com.depromeet.checkout.core.member.WithdrawalReason
import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotEmpty
import java.time.Instant

data class KakaoLoginRequest(
    @Schema(description = "카카오가 리다이렉트 URI 로 넘겨준 인가 코드")
    @NotBlank
    val code: String,
    @Schema(
        description = "인가 코드를 받은 웹 콜백 주소. 인가 요청에 쓴 값과 같아야 하고, 서버 환경별 허용 목록에 글자 그대로 있어야 한다",
        example = "https://web.example.com/auth/kakao/callback",
    )
    @NotBlank
    val redirectUri: String,
)

data class AppleLoginRequest(
    @Schema(description = "애플이 웹 콜백으로 넘겨준 인가 코드")
    @NotBlank
    val code: String,
    @Schema(
        description = "인가 코드를 받은 웹 콜백 주소. 인가 요청에 쓴 값과 같아야 하고, 서버 환경별 허용 목록에 글자 그대로 있어야 한다",
        example = "https://web.example.com/auth/apple/callback",
    )
    @NotBlank
    val redirectUri: String,
    @Schema(description = "사용자 이름. 애플이 첫 로그인 때만 콜백으로 준다. 성과 이름을 한 줄로 합쳐 보내고, 없으면 뺀다")
    val name: String? = null,
)

/** 애플이 보내는 서버 알림. 필드 이름은 애플이 정한 것이다. */
data class AppleNotificationRequest(
    @Schema(description = "애플이 서명한 JWT")
    @NotBlank
    val payload: String,
)

/**
 * 리프레시 토큰을 받는 요청. 토큰은 응답 본문으로 주고 요청 본문으로 받는다.
 * 웹이 httpOnly 쿠키를 원하면 이 요청과 [TokenResponse]·[LoginResponse] 의 리프레시 필드만 쿠키로 바꾼다.
 */
data class RefreshTokenRequest(
    @NotBlank
    val refreshToken: String,
)

data class LoginResponse(
    val memberId: Long,
    @Schema(description = "이번 로그인으로 가입했는지")
    val newMember: Boolean,
    @Schema(description = "참이면 약관 동의 화면을 띄우고 POST /api/v1/members/me/terms-agreements 를 부른다")
    val termsAgreementRequired: Boolean,
    val accessToken: String,
    val accessTokenExpiresAt: Instant,
    val refreshToken: String,
    val refreshTokenExpiresAt: Instant,
) {
    companion object {
        fun from(result: LoginResult) = LoginResponse(
            memberId = result.memberId,
            newMember = result.newMember,
            termsAgreementRequired = result.termsAgreementRequired,
            accessToken = result.tokens.accessToken,
            accessTokenExpiresAt = result.tokens.accessTokenExpiresAt,
            refreshToken = result.tokens.refreshToken,
            refreshTokenExpiresAt = result.tokens.refreshTokenExpiresAt,
        )
    }
}

data class TokenResponse(
    val accessToken: String,
    val accessTokenExpiresAt: Instant,
    val refreshToken: String,
    val refreshTokenExpiresAt: Instant,
) {
    companion object {
        fun from(tokens: IssuedTokens) = TokenResponse(
            accessToken = tokens.accessToken,
            accessTokenExpiresAt = tokens.accessTokenExpiresAt,
            refreshToken = tokens.refreshToken,
            refreshTokenExpiresAt = tokens.refreshTokenExpiresAt,
        )
    }
}

data class TermsAgreementRequest(
    @Schema(description = "동의한 약관 종류. 아직 동의하지 않은 필수 약관이 모두 있어야 한다")
    @NotEmpty
    val termsTypes: Set<TermsType>,
)

data class MyInfoResponse(
    val memberId: Long,
    @Schema(description = "카카오 닉네임")
    val nickname: String,
    @Schema(description = "로그인 방식. 지금은 KAKAO 만 나온다(애플 로그인은 준비 중)")
    val loginProvider: AuthProvider,
    @Schema(description = "가린 카카오 이메일(@ 앞 두 글자만 남김). 카카오 이메일이 없으면 null", example = "hy****@kakao.com")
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
