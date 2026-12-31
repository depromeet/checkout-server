package com.depromeet.checkout.api.web.member

import com.depromeet.checkout.api.config.SecurityConfig
import com.depromeet.checkout.api.web.common.AuthenticationErrorEntryPoint
import com.depromeet.checkout.api.web.common.TestJwt
import com.depromeet.checkout.core.auth.AuthService
import com.depromeet.checkout.core.auth.WithdrawalReason
import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.common.error.CommonError
import com.depromeet.checkout.core.member.AuthError
import com.depromeet.checkout.core.member.AuthProvider
import com.depromeet.checkout.core.member.MemberTermsService
import com.depromeet.checkout.core.member.MyInfo
import com.depromeet.checkout.core.member.TermsAgreementStatus
import com.depromeet.checkout.core.member.TermsType
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.BDDMockito.willThrow
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Instant

@WebMvcTest(controllers = [MemberController::class])
@Import(SecurityConfig::class, AuthenticationErrorEntryPoint::class, TestJwt.DecoderConfig::class)
class MemberControllerTest {
    @Autowired
    private lateinit var mockMvc: MockMvc

    @MockitoBean
    private lateinit var authService: AuthService

    @MockitoBean
    private lateinit var memberTermsService: MemberTermsService

    @Test
    fun `약관 동의는 현재 사용자의 동의로 기록하고 204 로 응답한다`() {
        mockMvc
            .perform(agree(TestJwt.token(42), """{"termsTypes":["SERVICE","PRIVACY"]}"""))
            .andExpect(status().isNoContent)

        verify(memberTermsService).agreeToTerms(42, mapOf(TermsType.SERVICE to 1, TermsType.PRIVACY to 1))
    }

    @Test
    fun `필수 약관이 빠지면 400 AUTH_REQUIRED_TERMS_NOT_AGREED 로 응답한다`() {
        willThrow(AppException(AuthError.AUTH_REQUIRED_TERMS_NOT_AGREED, "test"))
            .given(memberTermsService).agreeToTerms(42, mapOf(TermsType.SERVICE to 1))

        mockMvc
            .perform(agree(TestJwt.token(42), """{"termsTypes":["SERVICE"]}"""))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("AUTH_REQUIRED_TERMS_NOT_AGREED"))
    }

    @Test
    fun `약관마다 화면에 보여 준 버전을 넘긴다`() {
        mockMvc
            .perform(
                agree(
                    TestJwt.token(42),
                    """{"termsTypes":["PRIVACY","AI_TRANSFER"],"versions":{"PRIVACY":"1","AI_TRANSFER":"10"}}""",
                ),
            )
            .andExpect(status().isNoContent)

        verify(memberTermsService).agreeToTerms(42, mapOf(TermsType.PRIVACY to 1, TermsType.AI_TRANSFER to 10))
    }

    @Test
    fun `버전을 보내지 않은 약관은 버전 1 을 본 것으로 넘긴다`() {
        val expected = mapOf(
            """{"termsTypes":["AI_TRANSFER"],"versions":null}""" to mapOf(TermsType.AI_TRANSFER to 1),
            """{"termsTypes":["SERVICE"],"versions":{}}""" to mapOf(TermsType.SERVICE to 1),
            """{"termsTypes":["PRIVACY","AI_TRANSFER"],"versions":{"AI_TRANSFER":"2"}}""" to
                mapOf(TermsType.PRIVACY to 1, TermsType.AI_TRANSFER to 2),
        )

        for ((body, versions) in expected) {
            mockMvc.perform(agree(TestJwt.token(42), body)).andExpect(status().isNoContent)

            verify(memberTermsService).agreeToTerms(42, versions)
        }
    }

    @Test
    fun `동의하지 않은 약관의 버전은 무시한다`() {
        mockMvc
            .perform(agree(TestJwt.token(42), """{"termsTypes":["SERVICE"],"versions":{"AI_TRANSFER":"2"}}"""))
            .andExpect(status().isNoContent)

        verify(memberTermsService).agreeToTerms(42, mapOf(TermsType.SERVICE to 1))
    }

    @Test
    fun `버전이 숫자가 아니면 400 으로 응답하고 동의하지 않는다`() {
        val texts = listOf("abc", "", " 2", "-1", "+2", "1.0", "1234567890").map { "\"$it\"" }
        for (version in texts + listOf("null", "{}")) {
            mockMvc
                .perform(
                    agree(TestJwt.token(42), """{"termsTypes":["AI_TRANSFER"],"versions":{"AI_TRANSFER":$version}}"""),
                )
                .andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
        }

        verifyNoInteractions(authService, memberTermsService)
    }

    @Test
    fun `버전에 모르는 약관이나 순서 번호가 섞이면 400 으로 응답하고 동의하지 않는다`() {
        for (type in listOf("MARKETING_UNKNOWN", "2", "")) {
            mockMvc
                .perform(
                    agree(
                        TestJwt.token(42),
                        """{"termsTypes":["AI_TRANSFER"],"versions":{"AI_TRANSFER":"1","$type":"1"}}""",
                    ),
                )
                .andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
        }

        verifyNoInteractions(authService, memberTermsService)
    }

    @Test
    fun `모르는 약관 종류면 400 으로 응답한다`() {
        mockMvc
            .perform(agree(TestJwt.token(42), """{"termsTypes":["MARKETING_UNKNOWN"]}"""))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("INVALID_INPUT"))

        verifyNoInteractions(authService, memberTermsService)
    }

    @Test
    fun `약관 종류를 이름 대신 순서 번호로 보내면 400 으로 응답하고 동의하지 않는다`() {
        listOf("""{"termsTypes":[0,1,2]}""", """{"termsTypes":["0","1"]}""").forEach { body ->
            mockMvc
                .perform(agree(TestJwt.token(42), body))
                .andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
        }

        verifyNoInteractions(authService, memberTermsService)
    }

    @Test
    fun `약관 종류가 비어 있으면 400 으로 응답한다`() {
        mockMvc
            .perform(agree(TestJwt.token(42), """{"termsTypes":[]}"""))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
    }

    @Test
    fun `토큰 없이 약관에 동의하면 401 로 응답한다`() {
        mockMvc
            .perform(
                post("/api/v1/members/me/terms-agreements")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""{"termsTypes":["SERVICE","PRIVACY"]}"""),
            )
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.code").value("AUTH_UNAUTHORIZED"))

        verifyNoInteractions(authService, memberTermsService)
    }

    @Test
    fun `내 정보를 data 로 감싸 준다`() {
        given(memberTermsService.myInfo(42)).willReturn(
            MyInfo(42, "나현", AuthProvider.KAKAO, "hy****@kakao.com", NOW, false, true),
        )

        mockMvc
            .perform(get("/api/v1/members/me").header(HttpHeaders.AUTHORIZATION, "Bearer ${TestJwt.token(42)}"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.memberId").value(42))
            .andExpect(jsonPath("$.data.nickname").value("나현"))
            .andExpect(jsonPath("$.data.loginProvider").value("KAKAO"))
            .andExpect(jsonPath("$.data.email").value("hy****@kakao.com"))
            .andExpect(jsonPath("$.data.joinedAt").value("2026-12-12T03:00:00Z"))
            .andExpect(jsonPath("$.data.termsAgreementRequired").value(false))
            .andExpect(jsonPath("$.data.aiTransferAgreed").value(true))
    }

    @Test
    fun `이메일이 없으면 내 정보의 email 은 null 이다`() {
        given(memberTermsService.myInfo(42)).willReturn(MyInfo(42, "나현", AuthProvider.KAKAO, null, NOW, false, true))

        mockMvc
            .perform(get("/api/v1/members/me").header(HttpHeaders.AUTHORIZATION, "Bearer ${TestJwt.token(42)}"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.email").value(null as Any?))
    }

    @Test
    fun `토큰 없이 내 정보를 부르면 401 로 응답한다`() {
        mockMvc
            .perform(get("/api/v1/members/me"))
            .andExpect(status().isUnauthorized)

        verifyNoInteractions(authService, memberTermsService)
    }

    @Test
    fun `약관 동의 상태를 종류마다 준다`() {
        given(memberTermsService.termsAgreementStatuses(42)).willReturn(
            listOf(
                TermsAgreementStatus(TermsType.SERVICE, true, 1, true, NOW),
                TermsAgreementStatus(TermsType.AI_TRANSFER, false, 1, true, null),
            ),
        )

        mockMvc
            .perform(
                get("/api/v1/members/me/terms-agreements")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer ${TestJwt.token(42)}"),
            )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.agreements[0].type").value("SERVICE"))
            .andExpect(jsonPath("$.data.agreements[0].required").value(true))
            .andExpect(jsonPath("$.data.agreements[0].version").value("1"))
            .andExpect(jsonPath("$.data.agreements[0].agreed").value(true))
            .andExpect(jsonPath("$.data.agreements[0].agreedAt").value("2026-12-12T03:00:00Z"))
            .andExpect(jsonPath("$.data.agreements[1].type").value("AI_TRANSFER"))
            .andExpect(jsonPath("$.data.agreements[1].agreedAt").value(null as Any?))
    }

    @Test
    fun `동의 철회는 현재 사용자의 철회로 기록하고 204 로 응답한다`() {
        mockMvc
            .perform(withdraw(TestJwt.token(42), "AI_TRANSFER"))
            .andExpect(status().isNoContent)

        verify(memberTermsService).withdrawTerms(42, TermsType.AI_TRANSFER)
    }

    @Test
    fun `철회할 수 없는 약관이면 400 INVALID_INPUT 으로 응답한다`() {
        willThrow(AppException(CommonError.INVALID_INPUT, "test"))
            .given(memberTermsService).withdrawTerms(42, TermsType.SERVICE)

        mockMvc
            .perform(withdraw(TestJwt.token(42), "SERVICE"))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
    }

    @Test
    fun `모르는 약관 종류를 철회하면 400 으로 응답한다`() {
        mockMvc
            .perform(withdraw(TestJwt.token(42), "MARKETING_UNKNOWN"))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("INVALID_INPUT"))

        verifyNoInteractions(authService, memberTermsService)
    }

    @Test
    fun `탈퇴는 현재 사용자를 고른 사유로 탈퇴시키고 204 로 응답한다`() {
        mockMvc
            .perform(leave(TestJwt.token(42), """{"reasons":["CHAT_HARD_TO_FIND","USE_LESS_THAN_EXPECTED"]}"""))
            .andExpect(status().isNoContent)

        verify(authService).withdraw(
            42,
            setOf(WithdrawalReason.CHAT_HARD_TO_FIND, WithdrawalReason.USE_LESS_THAN_EXPECTED),
        )
    }

    @Test
    fun `탈퇴 사유가 비었거나 없으면 400 으로 응답한다`() {
        for (body in listOf("""{"reasons":[]}""", "{}")) {
            mockMvc
                .perform(leave(TestJwt.token(42), body))
                .andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
        }

        verifyNoInteractions(authService, memberTermsService)
    }

    @Test
    fun `탈퇴 사유에 null 이 들어 있으면 400 으로 응답한다`() {
        mockMvc
            .perform(leave(TestJwt.token(42), """{"reasons":[null]}"""))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("INVALID_INPUT"))

        verifyNoInteractions(authService, memberTermsService)
    }

    @Test
    fun `모르는 탈퇴 사유 코드면 400 으로 응답한다`() {
        mockMvc
            .perform(leave(TestJwt.token(42), """{"reasons":["TOO_EXPENSIVE"]}"""))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("INVALID_INPUT"))

        verifyNoInteractions(authService, memberTermsService)
    }

    @Test
    fun `카카오 연결 끊기에 실패하면 503 AUTH_OAUTH_UNAVAILABLE 로 응답한다`() {
        willThrow(AppException(AuthError.AUTH_OAUTH_UNAVAILABLE, "test"))
            .given(authService).withdraw(42, setOf(WithdrawalReason.OTHER))

        mockMvc
            .perform(leave(TestJwt.token(42), """{"reasons":["OTHER"]}"""))
            .andExpect(status().isServiceUnavailable)
            .andExpect(jsonPath("$.code").value("AUTH_OAUTH_UNAVAILABLE"))
    }

    @Test
    fun `토큰 없이 탈퇴하면 401 로 응답한다`() {
        mockMvc
            .perform(
                delete(
                    "/api/v1/members/me",
                ).contentType(MediaType.APPLICATION_JSON).content("""{"reasons":["OTHER"]}"""),
            )
            .andExpect(status().isUnauthorized)

        verifyNoInteractions(authService, memberTermsService)
    }

    private fun leave(token: String, body: String) = delete("/api/v1/members/me")
        .header(HttpHeaders.AUTHORIZATION, "Bearer $token")
        .contentType(MediaType.APPLICATION_JSON)
        .content(body)

    private fun withdraw(token: String, type: String) = delete("/api/v1/members/me/terms-agreements/$type")
        .header(HttpHeaders.AUTHORIZATION, "Bearer $token")

    private fun agree(token: String, body: String) = post("/api/v1/members/me/terms-agreements")
        .header(HttpHeaders.AUTHORIZATION, "Bearer $token")
        .contentType(MediaType.APPLICATION_JSON)
        .content(body)

    companion object {
        private val NOW = Instant.parse("2026-12-12T03:00:00Z")
    }
}
