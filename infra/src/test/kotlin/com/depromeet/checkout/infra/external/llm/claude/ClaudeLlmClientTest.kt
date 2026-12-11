package com.depromeet.checkout.infra.external.llm.claude

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.llm.LlmError
import com.depromeet.checkout.core.llm.LlmRequest
import com.depromeet.checkout.core.llm.LlmResponse
import com.depromeet.checkout.infra.external.ObservationRecorder
import com.depromeet.checkout.infra.external.llm.LlmCreditExhaustedException
import com.depromeet.checkout.infra.external.value
import io.micrometer.observation.ObservationRegistry
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import tools.jackson.databind.json.JsonMapper
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@ExtendWith(OutputCaptureExtension::class)
class ClaudeLlmClientTest {
    private val server = MockWebServer()
    private lateinit var client: ClaudeLlmClient
    private val request = LlmRequest(systemInstruction = "지시문", prompt = "프롬프트")

    @BeforeEach
    fun setUp() {
        server.start()
        // 응답 타임아웃은 본문을 다 읽을 때까지 걸린다. 첫 호출의 JSON 변환기 초기화가 느린 CI 에서도 넘지 않게 넉넉히 둔다.
        client = clientWith(apiKey = "test-api-key", readTimeout = Duration.ofSeconds(5))
    }

    @AfterEach
    fun tearDown() {
        server.close()
    }

    @Test
    fun `호출을 트레이스 구간으로 남긴다`() {
        server.enqueue(json(200, SUCCESS_BODY))
        val recorder = ObservationRecorder()

        clientWith(
            apiKey = "test-api-key",
            readTimeout = Duration.ofSeconds(5),
            observationRegistry = recorder.registry,
        ).generate(request)

        assertEquals(listOf(server.hostName), recorder.named("http.client.requests").map { it.value("client.name") })
    }

    private fun clientWith(
        apiKey: String,
        readTimeout: Duration,
        observationRegistry: ObservationRegistry = ObservationRegistry.NOOP,
    ) = ClaudeLlmClient(
        ClaudeProperties(
            apiKey = apiKey,
            model = "claude-test",
            baseUrl = server.url("/").toString().removeSuffix("/"),
            connectTimeout = Duration.ofMillis(500),
            readTimeout = readTimeout,
        ),
        observationRegistry = observationRegistry,
    )

    @Test
    fun `응답 텍스트와 실제 응답한 모델과 토큰 수를 돌려준다`() {
        server.enqueue(json(200, SUCCESS_BODY))

        val response = client.generate(request)

        assertEquals(
            LlmResponse(text = "요약입니다", model = "claude-test-actual", inputTokens = 120, outputTokens = 45),
            response,
        )
    }

    @Test
    fun `캐시 토큰은 입력 토큰에 더한다`() {
        // Anthropic 문서: 요청의 전체 입력 토큰은 input_tokens, cache_creation_input_tokens, cache_read_input_tokens 의 합이다.
        server.enqueue(
            json(
                200,
                """{"model":"m","content":[{"type":"text","text":"t"}],
                   "usage":{"input_tokens":10,"cache_creation_input_tokens":5,"cache_read_input_tokens":3,"output_tokens":2}}""",
            ),
        )

        assertEquals(18, client.generate(request).inputTokens)
    }

    @Test
    fun `메시지 경로로 보내고 키와 API 버전은 헤더에 싣는다`() {
        server.enqueue(json(200, SUCCESS_BODY))

        client.generate(request)

        val recorded = server.takeRequest()
        assertEquals("POST", recorded.method)
        assertEquals("/v1/messages", recorded.url.encodedPath)
        assertEquals("test-api-key", recorded.headers["x-api-key"])
        assertEquals("2026-10-21", recorded.headers["anthropic-version"])
    }

    @Test
    fun `모델과 지시문과 프롬프트를 요청 본문에 담는다`() {
        server.enqueue(json(200, SUCCESS_BODY))

        client.generate(request)

        val body = JsonMapper.builder().build().readTree(server.takeRequest().body!!.utf8())
        assertEquals("claude-test", body.at("/model").asString())
        assertTrue(body.at("/max_tokens").asInt() > 0)
        assertEquals("지시문", body.at("/system").asString())
        assertEquals("user", body.at("/messages/0/role").asString())
        assertEquals("프롬프트", body.at("/messages/0/content").asString())
    }

    @Test
    fun `지시문이 없으면 보내지 않는다`() {
        server.enqueue(json(200, SUCCESS_BODY))

        client.generate(LlmRequest(systemInstruction = null, prompt = "프롬프트"))

        val body = JsonMapper.builder().build().readTree(server.takeRequest().body!!.utf8())
        assertFalse(body.has("system"))
    }

    @Test
    fun `텍스트 블록만 이어 붙이고 생각 블록은 버린다`() {
        server.enqueue(
            json(
                200,
                """{"model":"m","content":[{"type":"thinking","thinking":""},{"type":"text","text":"앞"},
                   {"type":"text","text":"뒤"}],"usage":{"input_tokens":1,"output_tokens":2}}""",
            ),
        )

        assertEquals("앞뒤", client.generate(request).text)
    }

    @Test
    fun `텍스트가 없어도 사용량이 있으면 빈 텍스트와 토큰 수를 돌려준다`() {
        // 거절(refusal)이면 텍스트가 없다. 토큰은 이미 과금됐으므로 실패 판단은 LlmService 가 사용량을 기록한 뒤 한다.
        server.enqueue(
            json(
                200,
                """{"model":"m","content":[],"stop_reason":"refusal","usage":{"input_tokens":10,"output_tokens":0}}""",
            ),
        )

        val response = client.generate(request)

        assertEquals(LlmResponse(text = "", model = "m", inputTokens = 10, outputTokens = 0), response)
    }

    @Test
    fun `텍스트도 사용량도 없는 응답은 연동 실패로 바꾼다`() {
        server.enqueue(json(200, """{"model":"m","content":[]}"""))

        val error = assertFailsWith<AppException> { client.generate(request) }

        assertEquals(LlmError.LLM_UNAVAILABLE, error.errorCode)
    }

    @Test
    fun `호출 한도 초과는 다른 실패와 구분한다`() {
        server.enqueue(json(429, errorBody("rate_limit_error", "Number of request tokens has exceeded your limit")))

        val error = assertFailsWith<AppException> { client.generate(request) }

        assertEquals(LlmError.LLM_RATE_LIMITED, error.errorCode)
    }

    @Test
    fun `서버 오류는 연동 실패로 바꾼다`() {
        server.enqueue(json(500, errorBody("api_error", "Internal server error")))

        val error = assertFailsWith<AppException> { client.generate(request) }

        assertEquals(LlmError.LLM_UNAVAILABLE, error.errorCode)
    }

    @Test
    fun `과부하는 연동 실패로 바꾼다`() {
        server.enqueue(json(529, errorBody("overloaded_error", "Overloaded")))

        val error = assertFailsWith<AppException> { client.generate(request) }

        assertEquals(LlmError.LLM_UNAVAILABLE, error.errorCode)
    }

    @Test
    fun `결제 오류는 크레딧 소진으로 구분한다`() {
        server.enqueue(json(402, errorBody("billing_error", "billing problem")))

        assertFailsWith<LlmCreditExhaustedException> { client.generate(request) }
    }

    @Test
    fun `월 지출 한도 도달은 크레딧 소진으로 구분한다`() {
        server.enqueue(
            json(
                429,
                """{"type":"error","error":{"type":"rate_limit_error","message":"You have reached your API usage limits",
                   "details":{"error_code":"enforced_spend_limit_reached"}},"request_id":"req_1"}""",
            ),
        )

        assertFailsWith<LlmCreditExhaustedException> { client.generate(request) }
    }

    @Test
    fun `직접 정한 지출 한도 도달은 크레딧 소진으로 구분한다`() {
        server.enqueue(
            json(
                400,
                errorBody(
                    "invalid_request_error",
                    "You have reached your specified API usage limits. You will regain access on ...",
                ),
            ),
        )

        assertFailsWith<LlmCreditExhaustedException> { client.generate(request) }
    }

    @Test
    fun `선불 잔액 부족은 크레딧 소진으로 구분한다`() {
        // 공식 문서에는 없고, 알려진 응답 형태(400 invalid_request_error, "credit balance is too low")를 따른다.
        server.enqueue(
            json(
                400,
                errorBody(
                    "invalid_request_error",
                    "Your credit balance is too low to access the Anthropic API. Please go to Plans & Billing to upgrade or purchase credits.",
                ),
            ),
        )

        assertFailsWith<LlmCreditExhaustedException> { client.generate(request) }
    }

    @Test
    fun `판정에 안 걸린 잘못된 요청은 상태 코드와 오류 종류만 경고로 남긴다`(output: CapturedOutput) {
        server.enqueue(json(400, errorBody("invalid_request_error", "claude-body-marker")))

        assertFailsWith<AppException> { client.generate(request) }

        val warn = output.out.lines().single { "Claude 호출 실패" in it }
        assertTrue("WARN" in warn && "status=400" in warn && "vendorType=invalid_request_error" in warn, warn)
        assertFalse("claude-body-marker" in output.out, "응답 본문이 로그에 남았다")
    }

    @Test
    fun `그 밖의 잘못된 요청은 연동 실패로 바꾼다`() {
        server.enqueue(json(400, errorBody("invalid_request_error", "max_tokens: field required")))

        val error = assertFailsWith<AppException> { client.generate(request) }

        assertEquals(LlmError.LLM_UNAVAILABLE, error.errorCode)
    }

    @Test
    fun `형식이 맞지 않는 응답은 연동 실패로 바꾼다`() {
        server.enqueue(json(200, "not-json"))

        val error = assertFailsWith<AppException> { client.generate(request) }

        assertEquals(LlmError.LLM_UNAVAILABLE, error.errorCode)
    }

    @Test
    fun `요청에 준 타임아웃이 설정보다 짧으면 그 시간이 지나면 연동 실패다`() {
        server.enqueue(MockResponse.Builder().code(200).headersDelay(2, TimeUnit.SECONDS).body(SUCCESS_BODY).build())

        val error = assertFailsWith<AppException> { client.generate(request.copy(timeout = Duration.ofMillis(300))) }

        assertEquals(LlmError.LLM_UNAVAILABLE, error.errorCode)
    }

    @Test
    fun `응답 시간을 넘기면 연동 실패로 바꾼다`() {
        server.enqueue(MockResponse.Builder().code(200).headersDelay(2, TimeUnit.SECONDS).body(SUCCESS_BODY).build())
        val impatient = clientWith(apiKey = "test-api-key", readTimeout = Duration.ofMillis(300))

        val error = assertFailsWith<AppException> { impatient.generate(request) }

        assertEquals(LlmError.LLM_UNAVAILABLE, error.errorCode)
    }

    @Test
    fun `응답 본문과 프롬프트는 예외에 남기지 않는다`() {
        server.enqueue(json(400, errorBody("invalid_request_error", "claude-body-marker")))

        val error = assertFailsWith<AppException> { client.generate(LlmRequest(null, "prompt-marker")) }

        val messages = generateSequence<Throwable>(error) { it.cause }.mapNotNull { it.message }.toList()
        assertTrue(messages.none { "claude-body-marker" in it || "prompt-marker" in it }, "예외 메시지에 원문이 남았다: $messages")
    }

    @Test
    fun `키가 없으면 부르지 않고 연동 실패로 끝낸다`() {
        val unconfigured = clientWith(apiKey = "", readTimeout = Duration.ofSeconds(5))

        val error = assertFailsWith<AppException> { unconfigured.generate(request) }

        assertEquals(LlmError.LLM_UNAVAILABLE, error.errorCode)
        assertEquals(0, server.requestCount)
    }

    // 경보 llm-credit-exhausted 가 이 문구를 조회한다(user-features.yaml). 문구를 바꾸면 경보도 고친다.
    @Test
    fun `크레딧 소진은 경보가 찾는 문구와 벤더 사유 키로 경고를 남긴다`(output: CapturedOutput) {
        server.enqueue(json(402, errorBody("billing_error", "billing problem")))

        val error = assertFailsWith<LlmCreditExhaustedException> { client.generate(request) }

        val warn = output.out.lines().single { "크레딧" in it }
        assertTrue(" WARN " in warn, warn)
        assertTrue("Claude 크레딧\u00B7지출 한도 소진: status=402, vendorType=billing_error, vendorCode=null" in warn, warn)
        assertEquals(
            "Claude 크레딧\u00B7지출 한도가 소진됐다: status=402, vendorType=billing_error, vendorCode=null",
            error.message,
        )
        // 상세가 다른 줄(대체 LLM 없음 등)에 실려도 경보 문구로 세지지 않게 한다.
        assertFalse("Claude 크레딧\u00B7지출 한도 소진" in error.message!!, error.message)
    }

    @Test
    fun `호출 한도 초과는 벤더 사유 키로 경고를 남기고 상세에도 같은 키를 담는다`(output: CapturedOutput) {
        server.enqueue(json(429, errorBody("rate_limit_error", "limit")))

        val error = assertFailsWith<AppException> { client.generate(request) }

        val warn = output.out.lines().single { "Claude 호출 한도 초과" in it }
        assertTrue("Claude 호출 한도 초과: status=429, vendorType=rate_limit_error, vendorCode=null" in warn, warn)
        assertEquals("Claude 호출 한도를 넘었다: status=429, vendorType=rate_limit_error, vendorCode=null", error.detail)
    }

    @Test
    fun `서버 오류는 벤더 사유 키로 경고를 남긴다`(output: CapturedOutput) {
        server.enqueue(json(500, errorBody("api_error", "Internal server error")))

        val error = assertFailsWith<AppException> { client.generate(request) }

        val warn = output.out.lines().single { "Claude 호출 실패" in it }
        assertTrue("Claude 호출 실패: status=500, vendorType=api_error, vendorCode=null" in warn, warn)
        assertEquals("Claude 호출이 실패했다: status=500, vendorType=api_error, vendorCode=null", error.detail)
    }

    @Test
    fun `응답을 받지 못한 실패는 예외 종류를 cause 키로 남긴다`(output: CapturedOutput) {
        server.enqueue(MockResponse.Builder().code(200).headersDelay(2, TimeUnit.SECONDS).body(SUCCESS_BODY).build())

        val error = assertFailsWith<AppException> { client.generate(request.copy(timeout = Duration.ofMillis(300))) }

        val warn = output.out.lines().single { "Claude 호출 실패" in it }
        assertTrue(Regex("Claude 호출 실패: cause=[A-Za-z]+Exception$").containsMatchIn(warn), warn)
        assertTrue(error.detail!!.matches(Regex("Claude 호출이 실패했다: cause=[A-Za-z]+Exception")), error.detail)
    }

    @Test
    fun `키가 없거나 응답에 쓸 값이 없는 실패는 callFailReason 키로 남긴다`(output: CapturedOutput) {
        server.enqueue(json(200, """{"model":"m","content":[]}"""))

        assertFailsWith<AppException> { clientWith(apiKey = "", readTimeout = Duration.ofSeconds(5)).generate(request) }
        val error = assertFailsWith<AppException> { client.generate(request) }

        val warns = output.out.lines().filter { "Claude 호출 실패" in it }
        assertTrue(warns[0].endsWith("Claude 호출 실패: callFailReason=NO_API_KEY"), warns[0])
        assertTrue(warns[1].endsWith("Claude 호출 실패: callFailReason=NO_TEXT_OR_USAGE"), warns[1])
        assertEquals("Claude 호출이 실패했다: callFailReason=NO_TEXT_OR_USAGE", error.detail)
    }

    private fun json(code: Int, body: String): MockResponse = MockResponse.Builder()
        .code(code)
        .addHeader("Content-Type", "application/json")
        .body(body)
        .build()

    private fun errorBody(type: String, message: String) =
        """{"type":"error","error":{"type":"$type","message":"$message"},"request_id":"req_1"}"""

    companion object {
        private val SUCCESS_BODY = """
            {
              "id": "msg_1",
              "type": "message",
              "role": "assistant",
              "model": "claude-test-actual",
              "content": [{"type": "text", "text": "요약입니다"}],
              "stop_reason": "end_turn",
              "usage": {"input_tokens": 120, "output_tokens": 45}
            }
        """.trimIndent()
    }
}
