package com.depromeet.checkout.api.web.common

import com.depromeet.checkout.api.config.SecurityConfig
import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.common.error.CommonError
import com.depromeet.checkout.core.member.ActiveMember
import com.depromeet.checkout.core.member.AuthError
import com.depromeet.checkout.core.member.MemberStatusService
import com.depromeet.checkout.core.metric.UserActiveService
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.BDDMockito.given
import org.mockito.BDDMockito.willThrow
import org.mockito.Mockito
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RestController
import java.time.Duration
import javax.crypto.spec.SecretKeySpec
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 요청 인증, 활성 회원 확인과 현재 사용자 해석. 보안 설정과 테스트용 컨트롤러만 띄운다. */
@ExtendWith(OutputCaptureExtension::class)
@WebMvcTest(controllers = [AuthenticationTest.SampleController::class])
@Import(
    SecurityConfig::class,
    AuthenticationErrorEntryPoint::class,
    AuthenticationTest.SampleController::class,
    TestJwt.DecoderConfig::class,
)
class AuthenticationTest {
    @Autowired
    private lateinit var mockMvc: MockMvc

    @Autowired
    private lateinit var memberStatusService: MemberStatusService

    @Autowired
    private lateinit var userActiveService: UserActiveService

    @BeforeEach
    fun clearRecorded() {
        Mockito.clearInvocations(userActiveService, memberStatusService)
    }

    @Test
    fun `인증된 요청이면 활성 회원을 방문 기록에 넘긴다`() {
        mockMvc
            .perform(get("/sample/me").header(HttpHeaders.AUTHORIZATION, "Bearer ${TestJwt.token(42)}"))
            .andExpect(status().isOk)

        verify(userActiveService).record(ActiveMember(42, signupCompleted = true), fromShareSheet = false)
    }

    @Test
    fun `공유 시트 토큰의 요청도 활성 회원을 확인하고 공유 시트라고 방문 기록에 넘긴다`() {
        val token = TestJwt.token(42, shareSession = true)

        mockMvc
            .perform(get("/sample/me").header(HttpHeaders.AUTHORIZATION, "Bearer $token"))
            .andExpect(status().isOk)

        verify(memberStatusService).requireActive(42)
        verify(userActiveService).record(ActiveMember(42, signupCompleted = true), fromShareSheet = true)
    }

    @Test
    fun `가입을 마치지 않은 회원도 그대로 넘기고 셀지는 방문 기록이 정한다`() {
        given(memberStatusService.requireActive(55)).willReturn(ActiveMember(55, signupCompleted = false))

        mockMvc
            .perform(get("/sample/me").header(HttpHeaders.AUTHORIZATION, "Bearer ${TestJwt.token(55)}"))
            .andExpect(status().isOk)

        verify(userActiveService).record(ActiveMember(55, signupCompleted = false), fromShareSheet = false)
    }

    @Test
    fun `탈퇴한 회원의 요청과 토큰이 없는 요청은 방문 기록에 넘기지 않는다`() {
        willThrow(AppException(AuthError.AUTH_UNAUTHORIZED, "탈퇴")).given(memberStatusService).requireActive(78)

        mockMvc.perform(get("/sample/me").header(HttpHeaders.AUTHORIZATION, "Bearer ${TestJwt.token(78)}"))
        mockMvc.perform(get("/sample/me"))

        verifyNoInteractions(userActiveService)
    }

    @Test
    fun `유효한 액세스 토큰이면 컨트롤러가 현재 사용자 ID 를 받는다`() {
        mockMvc
            .perform(get("/sample/me").header(HttpHeaders.AUTHORIZATION, "Bearer ${TestJwt.token(42)}"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data").value(42))
    }

    @Test
    fun `탈퇴한 회원의 유효한 액세스 토큰이면 401 AUTH_UNAUTHORIZED 로 응답한다`() {
        willThrow(AppException(AuthError.AUTH_UNAUTHORIZED, "탈퇴")).given(memberStatusService).requireActive(77)

        mockMvc
            .perform(get("/sample/me").header(HttpHeaders.AUTHORIZATION, "Bearer ${TestJwt.token(77)}"))
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.code").value("AUTH_UNAUTHORIZED"))
    }

    @Test
    fun `현재 사용자를 받지 않는 경로도 탈퇴한 회원의 액세스 토큰이면 401 AUTH_UNAUTHORIZED 로 응답한다`() {
        willThrow(AppException(AuthError.AUTH_UNAUTHORIZED, "탈퇴")).given(memberStatusService).requireActive(77)

        mockMvc
            .perform(get("/sample/without-member").header(HttpHeaders.AUTHORIZATION, "Bearer ${TestJwt.token(77)}"))
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.code").value("AUTH_UNAUTHORIZED"))
    }

    @Test
    fun `현재 사용자를 받지 않는 경로도 인증된 요청이면 방문 기록에 넘긴다`() {
        mockMvc
            .perform(get("/sample/without-member").header(HttpHeaders.AUTHORIZATION, "Bearer ${TestJwt.token(42)}"))
            .andExpect(status().isOk)

        verify(userActiveService).record(ActiveMember(42, signupCompleted = true), fromShareSheet = false)
    }

    @Test
    fun `현재 사용자를 받는 요청도 회원은 한 번만 조회한다`() {
        mockMvc
            .perform(get("/sample/me").header(HttpHeaders.AUTHORIZATION, "Bearer ${TestJwt.token(42)}"))
            .andExpect(status().isOk)

        verify(memberStatusService, times(1)).requireActive(42)
    }

    @Test
    fun `회원 확인 중 DB 오류가 나면 500 INTERNAL_ERROR 로 응답한다`() {
        willThrow(IllegalStateException("DB 연결 실패")).given(memberStatusService).requireActive(79)

        mockMvc
            .perform(get("/sample/me").header(HttpHeaders.AUTHORIZATION, "Bearer ${TestJwt.token(79)}"))
            .andExpect(status().isInternalServerError)
            .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
            .andExpect(jsonPath("$.message").value(CommonError.INTERNAL_ERROR.message))
    }

    @Test
    fun `토큰 없이 여는 경로는 유효한 토큰이 붙어 와도 회원을 조회하지 않는다`() {
        mockMvc
            .perform(get("/swagger-ui/sample").header(HttpHeaders.AUTHORIZATION, "Bearer ${TestJwt.token(42)}"))
            .andExpect(status().isOk)

        verifyNoInteractions(memberStatusService, userActiveService)
    }

    @Test
    fun `토큰이 없으면 401 AUTH_UNAUTHORIZED 로 응답한다`() {
        mockMvc
            .perform(get("/sample/me"))
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.code").value("AUTH_UNAUTHORIZED"))
    }

    @Test
    fun `다른 키로 서명한 토큰이면 401 AUTH_UNAUTHORIZED 로 응답한다`() {
        val forged = TestJwt.token(42, key = SecretKeySpec(ByteArray(32) { 9 }, "HmacSHA256"))

        mockMvc
            .perform(get("/sample/me").header(HttpHeaders.AUTHORIZATION, "Bearer $forged"))
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.code").value("AUTH_UNAUTHORIZED"))
    }

    @Test
    fun `토큰 형식이 아니면 401 AUTH_UNAUTHORIZED 로 응답한다`() {
        mockMvc
            .perform(get("/sample/me").header(HttpHeaders.AUTHORIZATION, "Bearer not-a-jwt"))
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.code").value("AUTH_UNAUTHORIZED"))
    }

    @Test
    fun `만료된 토큰이면 401 AUTH_TOKEN_EXPIRED 로 응답한다`() {
        val expired = TestJwt.token(42, issuedAt = TestJwt.NOW.minus(Duration.ofMinutes(31)))

        mockMvc
            .perform(get("/sample/me").header(HttpHeaders.AUTHORIZATION, "Bearer $expired"))
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.code").value("AUTH_TOKEN_EXPIRED"))
    }

    @Test
    fun `만료된 토큰은 웹이 재발급하는 정상 흐름이라 로그를 남기지 않는다`(output: CapturedOutput) {
        val expired = TestJwt.token(42, issuedAt = TestJwt.NOW.minus(Duration.ofMinutes(31)))

        mockMvc.perform(get("/sample/me").header(HttpHeaders.AUTHORIZATION, "Bearer $expired"))

        assertFalse("AUTH_TOKEN_EXPIRED" in output.out, output.out)
    }

    @Test
    fun `만료가 아닌 인증 실패는 요청의 메서드 · 경로와 원인 종류를 WARN 으로 남긴다`(output: CapturedOutput) {
        mockMvc.perform(
            get("/sample/me").queryParam("q", "query-marker").header(HttpHeaders.AUTHORIZATION, "Bearer not-a-jwt"),
        )

        val line = output.out.lines().single { "[AUTH_UNAUTHORIZED]" in it }
        assertTrue("WARN" in line, line)
        assertTrue(
            "[AUTH_UNAUTHORIZED] API 요청이 실패했다: method=GET, path=/sample/me, cause=InvalidBearerTokenException" in line,
            line,
        )
        assertFalse("not-a-jwt" in output.out, output.out)
        assertFalse("query-marker" in output.out, output.out)
    }

    @Test
    fun `탈퇴한 회원의 토큰으로 막힌 요청은 실패 로그에 회원 번호를 남긴다`(output: CapturedOutput) {
        willThrow(AppException(AuthError.AUTH_UNAUTHORIZED, "탈퇴")).given(memberStatusService).requireActive(77)

        mockMvc.perform(get("/sample/without-member").header(HttpHeaders.AUTHORIZATION, "Bearer ${TestJwt.token(77)}"))

        val line = output.out.lines().single { "[AUTH_UNAUTHORIZED]" in it }
        assertTrue("method=GET, path=/sample/without-member, memberId=77, detail=탈퇴" in line, line)
    }

    @Test
    fun `인증 API 는 토큰 없이 부를 수 있다`() {
        mockMvc
            .perform(post("/api/v1/auth/sample"))
            .andExpect(status().isOk)
    }

    @Test
    fun `인증 API 에 만료된 토큰이 붙어 와도 토큰을 검사하지 않는다`() {
        val expired = TestJwt.token(42, issuedAt = TestJwt.NOW.minus(Duration.ofMinutes(31)))

        mockMvc
            .perform(post("/api/v1/auth/sample").header(HttpHeaders.AUTHORIZATION, "Bearer $expired"))
            .andExpect(status().isOk)
    }

    @RestController
    class SampleController {
        @GetMapping("/sample/me")
        fun me(@CurrentMemberId memberId: Long) = ApiResponse(memberId)

        @GetMapping("/sample/without-member")
        fun withoutMember() = ApiResponse("ok")

        @GetMapping("/swagger-ui/sample")
        fun publicPath() = ApiResponse("ok")

        @PostMapping("/api/v1/auth/sample")
        fun open() = ApiResponse("ok")
    }
}
