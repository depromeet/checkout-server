package com.depromeet.checkout.infra.external.llm

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.llm.FakeLlmClient
import com.depromeet.checkout.core.llm.LlmError
import com.depromeet.checkout.core.llm.LlmRequest
import com.depromeet.checkout.core.llm.LlmResponse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

@ExtendWith(OutputCaptureExtension::class)
class FallbackLlmClientTest {
    private val primary =
        FakeLlmClient(LlmResponse(text = "기본", model = "claude-model", inputTokens = 1, outputTokens = 1))
    private val fallback =
        FakeLlmClient(LlmResponse(text = "대체", model = "gemini-model", inputTokens = 2, outputTokens = 2))
    private val client = FallbackLlmClient(primary = primary, fallback = fallback)
    private val request = LlmRequest(systemInstruction = "지시문", prompt = "프롬프트")

    @Test
    fun `기본 벤더가 응답하면 대체 벤더를 부르지 않는다`() {
        val response = client.generate(request)

        assertEquals("claude-model", response.model)
        assertEquals(0, fallback.requests.size)
    }

    @Test
    fun `기본 벤더의 크레딧이 소진되면 같은 요청으로 대체 벤더를 부르고 그 응답을 돌려준다`() {
        primary.failWith = LlmCreditExhaustedException("claude status=402")

        val response = client.generate(request)

        assertEquals(LlmResponse(text = "대체", model = "gemini-model", inputTokens = 2, outputTokens = 2), response)
        assertEquals(listOf(request), fallback.requests)
    }

    @Test
    fun `대체 벤더로 넘길 때 소진 사유만 경고로 남긴다`(output: CapturedOutput) {
        primary.failWith = LlmCreditExhaustedException("claude status=402, vendorType=billing_error, vendorCode=null")

        client.generate(request)

        val warn = output.out.lines().single { "대체 LLM" in it }
        assertTrue(" WARN " in warn, warn)
        assertTrue(
            warn.endsWith(
                "기본 LLM 크레딧 소진, 대체 LLM 으로 넘긴다: detail=claude status=402, vendorType=billing_error, vendorCode=null",
            ),
            warn,
        )
    }

    @Test
    fun `기본 벤더의 호출 한도 초과는 대체 벤더로 넘기지 않는다`() {
        val rateLimited = AppException(LlmError.LLM_RATE_LIMITED, "claude status=429")
        primary.failWith = rateLimited

        val error = assertFailsWith<AppException> { client.generate(request) }

        assertSame(rateLimited, error)
        assertEquals(0, fallback.requests.size)
    }

    @Test
    fun `기본 벤더의 일시 장애는 대체 벤더로 넘기지 않는다`() {
        val unavailable = AppException(LlmError.LLM_UNAVAILABLE, "claude status=529")
        primary.failWith = unavailable

        val error = assertFailsWith<AppException> { client.generate(request) }

        assertSame(unavailable, error)
        assertEquals(0, fallback.requests.size)
    }

    @Test
    fun `대체 벤더도 실패하면 대체 벤더의 오류가 나간다`() {
        primary.failWith = LlmCreditExhaustedException("claude status=402")
        val fallbackError = AppException(LlmError.LLM_RATE_LIMITED, "gemini status=429")
        fallback.failWith = fallbackError

        val error = assertFailsWith<AppException> { client.generate(request) }

        assertSame(fallbackError, error)
    }

    @Test
    fun `대체 벤더가 없으면 크레딧 소진은 연동 실패로 끝낸다`() {
        // Gemini 키가 없어 Claude 만 쓸 때다. 소진 예외는 infra 밖으로 내보내지 않는다.
        primary.failWith = LlmCreditExhaustedException("claude status=402")
        val claudeOnly = FallbackLlmClient(primary = primary, fallback = null)

        val error = assertFailsWith<AppException> { claudeOnly.generate(request) }

        assertEquals(LlmError.LLM_UNAVAILABLE, error.errorCode)
    }

    @Test
    fun `대체 벤더까지 크레딧이 소진되면 연동 실패로 끝낸다`() {
        // 소진 예외는 infra 밖으로 내보내지 않는다. 대체 벤더 뒤에는 더 넘길 곳이 없다.
        primary.failWith = LlmCreditExhaustedException("claude status=402")
        fallback.failWith = LlmCreditExhaustedException("gemini status=402")

        val error = assertFailsWith<AppException> { client.generate(request) }

        assertEquals(LlmError.LLM_UNAVAILABLE, error.errorCode)
    }
}
