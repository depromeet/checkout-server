package com.depromeet.checkout.api.web.common

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.common.error.CommonError
import com.depromeet.checkout.core.item.ItemError
import com.depromeet.checkout.core.member.AuthError
import jakarta.validation.Valid
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.http.MediaType
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 응답 형식 규약 검사. DB 없이 컨트롤러와 예외 처리기만 띄운다. */
@ExtendWith(OutputCaptureExtension::class)
class GlobalExceptionHandlerTest {
    private val mockMvc: MockMvc =
        MockMvcBuilders
            .standaloneSetup(SampleController())
            .setControllerAdvice(GlobalExceptionHandler())
            .build()

    @AfterEach
    fun clearAuthentication() {
        SecurityContextHolder.clearContext()
    }

    @Test
    fun `성공 응답은 data 로 감싼다`() {
        mockMvc
            .perform(get("/sample/ok"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.name").value("sample"))
    }

    @Test
    fun `AppException 은 에러 코드의 분류로 상태 코드를 정한다`() {
        mockMvc
            .perform(get("/sample/not-found"))
            .andExpect(status().isNotFound)
            .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"))
            .andExpect(jsonPath("$.message").value(CommonError.RESOURCE_NOT_FOUND.message))
    }

    @Test
    fun `인증 실패 분류의 AppException 은 401 로 응답한다`() {
        mockMvc
            .perform(get("/sample/unauthorized"))
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.code").value("AUTH_INVALID_REFRESH_TOKEN"))
    }

    @Test
    fun `권한 없음 분류의 AppException 은 403 으로 응답한다`() {
        mockMvc
            .perform(get("/sample/forbidden"))
            .andExpect(status().isForbidden)
            .andExpect(jsonPath("$.code").value("AUTH_TERMS_AGREEMENT_REQUIRED"))
    }

    @Test
    fun `한도 초과 분류의 AppException 은 429 로 응답한다`() {
        mockMvc
            .perform(get("/sample/too-many-requests"))
            .andExpect(status().isTooManyRequests)
            .andExpect(jsonPath("$.code").value("ITEM_SAVE_LIMIT_EXCEEDED"))
    }

    @Test
    fun `외부 서비스 연동 실패 분류의 AppException 은 503 으로 응답하고 ERROR 로 남긴다`(output: CapturedOutput) {
        mockMvc
            .perform(get("/sample/service-unavailable"))
            .andExpect(status().isServiceUnavailable)
            .andExpect(jsonPath("$.code").value("AUTH_OAUTH_UNAVAILABLE"))
            .andExpect(jsonPath("$.message").value(AuthError.AUTH_OAUTH_UNAVAILABLE.message))

        val line = output.out.lines().single { "[AUTH_OAUTH_UNAVAILABLE]" in it }
        assertTrue("ERROR" in line, line)
    }

    @Test
    fun `외부 서비스 호출 한도 초과 분류의 AppException 은 503 으로 응답하지만 장애가 아니라 WARN 으로 남긴다`(output: CapturedOutput) {
        mockMvc
            .perform(get("/sample/upstream-rate-limited"))
            .andExpect(status().isServiceUnavailable)
            .andExpect(jsonPath("$.code").value("AUTH_OAUTH_RATE_LIMITED"))
            .andExpect(jsonPath("$.message").value(AuthError.AUTH_OAUTH_RATE_LIMITED.message))

        val line = output.out.lines().single { "[AUTH_OAUTH_RATE_LIMITED]" in it }
        assertTrue("WARN" in line && "ERROR" !in line, line)
    }

    @Test
    fun `예상하지 못한 예외는 500 으로 응답하고 내부 메시지를 노출하지 않는다`() {
        mockMvc
            .perform(get("/sample/unexpected"))
            .andExpect(status().isInternalServerError)
            .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
            .andExpect(jsonPath("$.message").value(CommonError.INTERNAL_ERROR.message))
    }

    @Test
    fun `읽을 수 없는 요청 본문은 400 으로 응답한다`() {
        mockMvc
            .perform(post("/sample/body").contentType(MediaType.APPLICATION_JSON).content("{ broken"))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
    }

    @Test
    fun `지원하지 않는 요청 방식은 405 로 응답한다`() {
        mockMvc
            .perform(post("/sample/ok"))
            .andExpect(status().isMethodNotAllowed)
            .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
    }

    @Test
    fun `Spring 이 던지는 그 밖의 예외는 그 예외의 상태 코드를 따른다`() {
        mockMvc
            .perform(post("/sample/body").contentType(MediaType.TEXT_PLAIN).content("text"))
            .andExpect(status().isUnsupportedMediaType)
            .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
    }

    @Test
    fun `실패 로그에 에러 코드 머리말과 요청의 메서드 · 쿼리를 뺀 경로 · 상세를 남긴다`(output: CapturedOutput) {
        mockMvc.perform(get("/sample/not-found").queryParam("cursor", "query-marker"))

        val line = output.out.lines().single { "[RESOURCE_NOT_FOUND]" in it }
        assertTrue("WARN" in line, line)
        assertTrue(
            "[RESOURCE_NOT_FOUND] API 요청이 실패했다: method=GET, path=/sample/not-found, detail=sample id=1" in line,
            line,
        )
        assertFalse("query-marker" in output.out, output.out)
    }

    @Test
    fun `인증된 요청의 실패 로그에는 회원 번호를 남긴다`(output: CapturedOutput) {
        val jwt = Jwt.withTokenValue("token").header("alg", "HS256").subject("42").build()
        SecurityContextHolder.getContext().authentication = JwtAuthenticationToken(jwt)

        mockMvc.perform(get("/sample/not-found"))

        val line = output.out.lines().single { "[RESOURCE_NOT_FOUND]" in it }
        assertTrue("method=GET, path=/sample/not-found, memberId=42, detail=sample id=1" in line, line)
    }

    @Test
    fun `직접 만들지 않은 예외는 메시지 대신 종류만 남기고 스택에서도 메시지를 뺀다`(output: CapturedOutput) {
        mockMvc.perform(get("/sample/unexpected"))

        val line = output.out.lines().single { "[INTERNAL_ERROR]" in it }
        assertTrue("ERROR" in line, line)
        assertTrue(
            "[INTERNAL_ERROR] API 요청이 실패했다: method=GET, path=/sample/unexpected, cause=IllegalStateException" in line,
            line,
        )
        assertFalse("내부 상태 메시지" in output.out, output.out)
        assertFalse("원인 메시지" in output.out, output.out)
        assertTrue("java.lang.IllegalStateException" in output.out, "스택에 예외 종류가 남아야 한다")
        assertTrue("SampleController.unexpected" in output.out, "스택에 우리 코드 프레임이 남아야 한다")
    }

    @Test
    fun `5xx AppException 의 스택은 상세를 남기고 원인 예외의 메시지는 뺀다`(output: CapturedOutput) {
        mockMvc.perform(get("/sample/service-unavailable-with-cause"))

        val line = output.out.lines().single { "[AUTH_OAUTH_UNAVAILABLE]" in it }
        assertTrue("method=GET, path=/sample/service-unavailable-with-cause, detail=sample" in line, line)
        assertFalse("원인 메시지" in output.out, output.out)
        assertTrue("java.io.IOException" in output.out, "스택에 원인 예외 종류가 남아야 한다")
    }

    @Test
    fun `요청 본문을 읽지 못한 실패는 예외 메시지 대신 종류만 남긴다`(output: CapturedOutput) {
        mockMvc.perform(post("/sample/body").contentType(MediaType.APPLICATION_JSON).content("{ body-marker"))

        val line = output.out.lines().single { "[INVALID_INPUT]" in it }
        assertTrue("method=POST, path=/sample/body, cause=HttpMessageNotReadableException" in line, line)
        assertFalse("body-marker" in output.out, output.out)
    }

    @Test
    fun `본문 검증 실패는 틀린 필드 이름과 어긴 규칙만 남기고 값은 남기지 않는다`(output: CapturedOutput) {
        mockMvc.perform(
            post("/sample/validated").contentType(MediaType.APPLICATION_JSON)
                .content("""{"title":" ","count":1,"memo":"value-marker"}"""),
        )

        val line = output.out.lines().single { "[INVALID_INPUT]" in it }
        assertTrue("cause=MethodArgumentNotValidException, fields=title:NotBlank" in line, line)
        assertFalse("value-marker" in output.out, output.out)
    }

    @Test
    fun `본문 필드의 형식이 틀리면 그 필드 이름과 Jackson 실패 종류만 남기고 값은 남기지 않는다`(output: CapturedOutput) {
        mockMvc.perform(
            post("/sample/validated").contentType(MediaType.APPLICATION_JSON)
                .content("""{"title":"ok","count":"value-marker"}"""),
        )

        val line = output.out.lines().single { "[INVALID_INPUT]" in it }
        assertTrue("cause=HttpMessageNotReadableException, fields=count:InvalidFormat" in line, line)
        assertFalse("value-marker" in output.out, output.out)
    }

    @Test
    fun `쿼리 파라미터가 빠지거나 형식이 틀리면 그 파라미터 이름과 규칙만 남긴다`(output: CapturedOutput) {
        mockMvc.perform(get("/sample/param"))
        mockMvc.perform(get("/sample/param").queryParam("size", "value-marker"))

        val lines = output.out.lines().filter { "[INVALID_INPUT]" in it }
        assertTrue("cause=MissingServletRequestParameterException, fields=size:missing" in lines[0], lines[0])
        assertTrue("cause=MethodArgumentTypeMismatchException, fields=size:typeMismatch" in lines[1], lines[1])
        assertFalse("value-marker" in output.out, output.out)
    }

    @Test
    fun `메서드 파라미터 검증 실패는 파라미터 이름과 어긴 규칙만 남긴다`(output: CapturedOutput) {
        mockMvc.perform(get("/sample/limited").queryParam("size", "-77"))

        val line = output.out.lines().single { "[INVALID_INPUT]" in it }
        assertTrue("cause=HandlerMethodValidationException, fields=size:Min" in line, line)
        assertFalse("-77" in line, line)
    }

    data class ValidatedBody(@field:NotBlank val title: String, val count: Int, val memo: String? = null)

    @RestController
    class SampleController {
        @GetMapping("/sample/ok")
        fun ok() = ApiResponse(mapOf("name" to "sample"))

        @GetMapping("/sample/not-found")
        fun notFound(): ApiResponse<Unit> = throw AppException(CommonError.RESOURCE_NOT_FOUND, "sample id=1")

        @GetMapping("/sample/unauthorized")
        fun unauthorized(): ApiResponse<Unit> = throw AppException(AuthError.AUTH_INVALID_REFRESH_TOKEN, "sample")

        @GetMapping("/sample/forbidden")
        fun forbidden(): ApiResponse<Unit> = throw AppException(AuthError.AUTH_TERMS_AGREEMENT_REQUIRED, "sample")

        @GetMapping("/sample/too-many-requests")
        fun tooManyRequests(): ApiResponse<Unit> = throw AppException(ItemError.ITEM_SAVE_LIMIT_EXCEEDED, "sample")

        @GetMapping("/sample/service-unavailable")
        fun serviceUnavailable(): ApiResponse<Unit> = throw AppException(AuthError.AUTH_OAUTH_UNAVAILABLE, "sample")

        @GetMapping("/sample/service-unavailable-with-cause")
        fun serviceUnavailableWithCause(): ApiResponse<Unit> =
            throw AppException(AuthError.AUTH_OAUTH_UNAVAILABLE, "sample", java.io.IOException("원인 메시지"))

        @GetMapping("/sample/upstream-rate-limited")
        fun upstreamRateLimited(): ApiResponse<Unit> = throw AppException(AuthError.AUTH_OAUTH_RATE_LIMITED, "sample")

        @GetMapping("/sample/unexpected")
        fun unexpected(): ApiResponse<Unit> =
            throw IllegalStateException("내부 상태 메시지", IllegalArgumentException("원인 메시지"))

        @PostMapping("/sample/validated")
        fun validated(@Valid @RequestBody body: ValidatedBody) = ApiResponse(body.title)

        @GetMapping("/sample/param")
        fun param(@RequestParam size: Int) = ApiResponse(size)

        @GetMapping("/sample/limited")
        fun limited(@RequestParam @Min(1) size: Int) = ApiResponse(size)

        @PostMapping("/sample/body")
        fun body(@RequestBody body: Map<String, String>) = ApiResponse(body)
    }
}
