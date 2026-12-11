package com.depromeet.checkout.api.web.common

import com.depromeet.checkout.api.config.SecurityConfig
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import kotlin.test.assertContains
import kotlin.test.assertFalse

/**
 * 요청 본문(JSON)의 문자열 값에 NUL 문자(U+0000)가 있으면 입구 한 곳([NulRejectingStringDeserializer])에서 400 `INVALID_INPUT`으로 거절한다.
 * 이 테스트의 요청 DTO([ProbeRequest])는 앱 코드에 없는 새 DTO 다. DTO · 컨트롤러에 아무것도 붙이지 않아도 모든 문자열 자리
 * (필수 · 선택 필드, 목록 원소, 안쪽 객체의 필드)가 막히는지 본다. 앱과 같은 Spring Boot 의 JSON 설정으로 읽도록 `@WebMvcTest`로 띄운다.
 */
@WebMvcTest(controllers = [RequestNulRejectionTest.ProbeController::class])
@Import(
    SecurityConfig::class,
    AuthenticationErrorEntryPoint::class,
    TestJwt.DecoderConfig::class,
    RequestNulRejectionTest.ProbeController::class,
)
@ExtendWith(OutputCaptureExtension::class)
class RequestNulRejectionTest {
    @Autowired
    private lateinit var mockMvc: MockMvc

    @Test
    fun `새 요청 DTO 의 어느 문자열 자리에 NUL 이 있어도 400 INVALID_INPUT 이다`() {
        val bodies = listOf(
            """{"title":"a\u0000","note":null,"tags":[],"inner":{"text":"b"}}""",
            """{"title":"a","note":"\u0000","tags":[],"inner":{"text":"b"}}""",
            """{"title":"a","note":null,"tags":["ok","x\u0000y"],"inner":{"text":"b"}}""",
            """{"title":"a","note":null,"tags":[],"inner":{"text":"\u0000b"}}""",
        )

        bodies.forEach { body ->
            mockMvc.perform(probe(body))
                .andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
        }
    }

    @Test
    fun `NUL 을 거절한 로그는 필드 이름과 규칙만 남기고 값은 남기지 않는다`(output: CapturedOutput) {
        mockMvc.perform(probe("""{"title":"a","note":null,"tags":[],"inner":{"text":"비밀메모\u0000"}}"""))
            .andExpect(status().isBadRequest)

        assertContains(
            output.out,
            "[INVALID_INPUT] API 요청이 실패했다: method=POST, path=/probe, memberId=42, " +
                "cause=HttpMessageNotReadableException, fields=inner.text:NulCharacter",
        )
        assertFalse(output.out.contains("비밀메모"))
    }

    @Test
    fun `한글 · 이모지 · 줄바꿈 · 탭이 든 값은 그대로 통과한다`() {
        val title = "주말에 갈 곳 🏕️\n둘째 줄\t탭"

        mockMvc.perform(probe("""{"title":"주말에 갈 곳 🏕️\n둘째 줄\t탭","note":"","tags":["😀"],"inner":{"text":"é"}}"""))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.title").value(title))
            .andExpect(jsonPath("$.data.note").value(""))
            .andExpect(jsonPath("$.data.tags[0]").value("😀"))
            .andExpect(jsonPath("$.data.inner.text").value("é"))
    }

    private fun probe(body: String) = post("/probe")
        .header(HttpHeaders.AUTHORIZATION, "Bearer ${TestJwt.token(42)}")
        .contentType(MediaType.APPLICATION_JSON)
        .content(body)

    data class ProbeInner(val text: String)

    data class ProbeRequest(val title: String, val note: String?, val tags: List<String>, val inner: ProbeInner)

    @RestController
    class ProbeController {
        @PostMapping("/probe")
        fun probe(@RequestBody request: ProbeRequest): ApiResponse<ProbeRequest> = ApiResponse(request)
    }
}
