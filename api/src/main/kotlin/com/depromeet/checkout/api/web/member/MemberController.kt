package com.depromeet.checkout.api.web.member

import com.depromeet.checkout.api.web.common.ApiResponse
import com.depromeet.checkout.api.web.common.CurrentMemberId
import com.depromeet.checkout.core.auth.AuthService
import com.depromeet.checkout.core.member.MemberTermsService
import com.depromeet.checkout.core.member.TermsType
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

@Tag(name = "회원")
@RestController
@RequestMapping("/api/v1/members/me")
class MemberController(private val authService: AuthService, private val memberTermsService: MemberTermsService) {
    @Operation(
        summary = "A-5 내 정보",
        description = "채팅 인사 문구의 닉네임, 계정 정보, 약관 동의가 남았는지(termsAgreementRequired), " +
            "외부 AI 전송에 동의한 상태인지(aiTransferAgreed)를 준다. termsAgreementRequired 를 먼저 보고, " +
            "거짓일 때 aiTransferAgreed 가 거짓이면 철회한 회원이다. 다시 동의한 뒤 다시 부르면 바로 풀린 상태가 온다.",
    )
    @GetMapping
    fun me(@Parameter(hidden = true) @CurrentMemberId memberId: Long): ApiResponse<MyInfoResponse> =
        ApiResponse(MyInfoResponse.from(memberTermsService.myInfo(memberId)))

    @Operation(
        summary = "A-8 회원 탈퇴",
        description = "탈퇴 사유를 하나 이상 받아 탈퇴한다. 로그인한 제공자(카카오 · 애플)와의 연결을 끊고 모든 기기의 리프레시 토큰을 지운다. " +
            "탈퇴한 뒤에는 남은 액세스 토큰도 401 AUTH_UNAUTHORIZED 이고, 같은 카카오 · 애플 계정으로 로그인하면 새 회원으로 가입된다. " +
            "데이터는 30일 보관한 뒤 지운다. 사유가 비었거나 모르는 코드면 400 INVALID_INPUT. " +
            "카카오 연결 끊기에 실패하면 아무것도 바뀌지 않고 503 AUTH_OAUTH_UNAVAILABLE(카카오 호출 한도 초과는 503 AUTH_OAUTH_RATE_LIMITED)이며, " +
            "그대로 다시 요청할 수 있다. 애플 연결 끊기는 실패해도 탈퇴하고 204 다.",
    )
    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun withdraw(
        @Parameter(hidden = true) @CurrentMemberId memberId: Long,
        @Valid @RequestBody request: WithdrawalRequest,
    ) {
        authService.withdraw(memberId, request.reasons)
    }

    @Operation(
        summary = "A-6 약관 동의 상태",
        description = "'개인정보 및 데이터 관리' 화면이 쓴다. 약관 종류마다 필수 여부, 지금 버전, 동의 여부, 마지막 동의 시각을 준다.",
    )
    @GetMapping("/terms-agreements")
    fun termsAgreements(
        @Parameter(hidden = true) @CurrentMemberId memberId: Long,
    ): ApiResponse<TermsAgreementStatusesResponse> =
        ApiResponse(TermsAgreementStatusesResponse.from(memberTermsService.termsAgreementStatuses(memberId)))

    @Operation(
        summary = "약관 동의",
        description = "로그인 응답의 termsAgreementRequired 가 참일 때 부른다. 약관마다 화면에 보여 준 버전(versions)과 동의 시각을 기록한다. " +
            "versions 가 없거나 빠진 약관은 버전 1 로 본다. 지금 버전보다 옛 버전이면 204 로 답하고 기록하지 않는다. " +
            "이때 약관 동의가 남은 회원은 termsAgreementRequired 가 참 그대로, 철회한 회원은 aiTransferAgreed 가 거짓 그대로다(A-5 로 확인). " +
            "지금 버전보다 높으면 받은 버전으로 기록하고 동의한 것으로 본다. 버전이 1~9자리 숫자 문자열이 아니면(null 포함) 400 INVALID_INPUT. " +
            "아직 동의하지 않은 필수 약관(외부 AI 전송 AI_TRANSFER 포함)이 빠지면 400 AUTH_REQUIRED_TERMS_NOT_AGREED. " +
            "이미 그 버전 이상에 동의한 약관은 다시 기록하지 않는다. 외부 AI 전송 동의를 철회한 회원은 AI_TRANSFER 없이 보내도 400 이 아니고, " +
            "다시 동의할 때 이 API 에 AI_TRANSFER 를 보낸다.",
    )
    @PostMapping("/terms-agreements")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun agreeToTerms(
        @Parameter(hidden = true) @CurrentMemberId memberId: Long,
        @Valid @RequestBody request: TermsAgreementRequest,
    ) {
        memberTermsService.agreeToTerms(memberId, request.shownVersions())
    }

    @Operation(
        summary = "A-7 동의 철회",
        description = "철회할 수 있는 것은 외부 AI 전송 동의(AI_TRANSFER)뿐이다. 다른 종류는 400 INVALID_INPUT. " +
            "철회해도 로그인은 되고, 외부 AI 로 보내는 API 만 403 AUTH_TERMS_AGREEMENT_REQUIRED 가 된다. " +
            "이미 철회한 상태이거나 동의한 적이 없어도 204 이고 기록하지 않는다. 다시 동의는 약관 동의 API 로 한다.",
    )
    @DeleteMapping("/terms-agreements/{type}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun withdrawTerms(@Parameter(hidden = true) @CurrentMemberId memberId: Long, @PathVariable type: TermsType) {
        memberTermsService.withdrawTerms(memberId, type)
    }
}
