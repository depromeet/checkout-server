package com.depromeet.checkout.core.auth

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.common.error.CommonError
import com.depromeet.checkout.core.member.AuthProvider
import com.depromeet.checkout.core.member.MemberTermsService
import com.depromeet.checkout.core.member.TermsType
import org.springframework.stereotype.Service

/** 개발용. 소셜 로그인 없이 테스트 회원으로 로그인한다. 부르는 경로는 운영에 없다(api `web/dev`). */
@Service
class TesterLoginService(private val authService: AuthService, private val memberTermsService: MemberTermsService) {
    /**
     * [number] 번 테스트 회원의 토큰을 준다. 비우면 공용 회원이다. 회원이 없으면 만들고, 필수 약관이 남아 있으면 모두 동의시킨다.
     * 외부 AI 전송 동의를 철회한 회원은 다시 동의시키지 않는다. 철회한 상태도 시험할 수 있어야 한다.
     */
    fun login(number: Int?): LoginResult {
        if (number != null && number !in NUMBERS) {
            throw AppException(CommonError.INVALID_INPUT, "테스트 회원 번호는 1~${NUMBERS.last}이다")
        }
        // 테스트 회원의 제공자는 코드와 이름을 그대로 사용자로 돌려준다. 돌아올 화면이 없어 리다이렉트 URI 는 비운다.
        val authorization = OAuthAuthorization.Web(
            code = "tester-${number ?: "shared"}",
            redirectUri = "",
            name = if (number == null) "테스터 공용" else "테스터$number",
        )
        val result = authService.login(AuthProvider.TESTER, authorization)
        if (!result.termsAgreementRequired) return result
        memberTermsService.agreeToTerms(result.memberId, TermsType.entries.associateWith { it.currentVersion })
        return result.copy(termsAgreementRequired = false)
    }

    companion object {
        private val NUMBERS = 1..5
    }
}
