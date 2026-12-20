package com.depromeet.checkout.infra.external.llm

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.llm.FakeEmbeddingClient
import com.depromeet.checkout.core.llm.FakeLlmUsageRepository
import com.depromeet.checkout.core.llm.LlmError
import com.depromeet.checkout.core.llm.LlmPurpose
import com.depromeet.checkout.core.llm.LlmRequest
import com.depromeet.checkout.core.llm.LlmService
import com.depromeet.checkout.core.llm.LlmUsageSettings
import com.depromeet.checkout.core.member.FakeMemberRepository
import com.depromeet.checkout.core.member.MemberAccountService
import com.depromeet.checkout.infra.external.llm.claude.ClaudeLlmClient
import com.depromeet.checkout.infra.external.llm.claude.ClaudeProperties
import com.depromeet.checkout.infra.external.llm.gemini.GeminiLlmClient
import com.depromeet.checkout.infra.external.llm.gemini.GeminiProperties
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** 실제 Claude·Gemini 클라이언트를 가짜 HTTP 서버에 붙여, 넘어가는 처리와 사용량 기록을 함께 확인한다. */
class ClaudeToGeminiFallbackTest {
    private val claudeServer = MockWebServer()
    private val geminiServer = MockWebServer()
    private val usageRepository = FakeLlmUsageRepository()
    private lateinit var service: LlmService
    private val request = LlmRequest(systemInstruction = null, prompt = "프롬프트")

    @BeforeEach
    fun setUp() {
        claudeServer.start()
        geminiServer.start()
        val claude = ClaudeLlmClient(
            ClaudeProperties(apiKey = "test-claude-key", model = "claude-test", baseUrl = claudeServer.baseUrl()),
        )
        val gemini = GeminiLlmClient(
            GeminiProperties(apiKey = "test-gemini-key", model = "gemini-test", baseUrl = geminiServer.baseUrl()),
        )
        service = LlmService(
            llmClient = FallbackLlmClient(primary = claude, fallback = gemini),
            embeddingClient = FakeEmbeddingClient(),
            usageRepository = usageRepository,
            memberAccountService = MemberAccountService(FakeMemberRepository()),
            settings = LlmUsageSettings(memberDailyTokenLimit = 1_000_000, globalDailyTokenLimit = 1_000_000),
            clock = Clock.fixed(Instant.parse("2026-12-02T00:00:00Z"), ZoneOffset.UTC),
        )
    }

    @AfterEach
    fun tearDown() {
        claudeServer.close()
        geminiServer.close()
    }

    @Test
    fun `Claude 가 응답하면 Claude 모델로 사용량을 기록한다`() {
        claudeServer.enqueue(json(200, CLAUDE_SUCCESS))

        service.generate(memberId = 1, purpose = LlmPurpose.ANALYZE, request = request)

        assertEquals(listOf("claude-test-actual"), usageRepository.all().map { it.model })
        assertEquals(0, geminiServer.requestCount)
    }

    @Test
    fun `Claude 크레딧이 소진되면 Gemini 가 응답하고 Gemini 모델로 사용량을 기록한다`() {
        claudeServer.enqueue(json(402, """{"type":"error","error":{"type":"billing_error","message":"m"}}"""))
        geminiServer.enqueue(json(200, GEMINI_SUCCESS))

        val response = service.generate(memberId = 1, purpose = LlmPurpose.ANALYZE, request = request)

        assertEquals("제미나이 요약", response.text)
        assertEquals(listOf("gemini-test-001"), usageRepository.all().map { it.model })
    }

    @Test
    fun `Claude 가 일시 오류를 주면 Gemini 를 부르지 않고 사용량도 기록하지 않는다`() {
        claudeServer.enqueue(json(529, """{"type":"error","error":{"type":"overloaded_error","message":"m"}}"""))

        val error = assertFailsWith<AppException> {
            service.generate(memberId = 1, purpose = LlmPurpose.ANALYZE, request = request)
        }

        assertEquals(LlmError.LLM_UNAVAILABLE, error.errorCode)
        assertEquals(0, geminiServer.requestCount)
        assertEquals(emptyList(), usageRepository.all())
    }

    private fun MockWebServer.baseUrl() = url("/").toString().removeSuffix("/")

    private fun json(code: Int, body: String): MockResponse = MockResponse.Builder()
        .code(code)
        .addHeader("Content-Type", "application/json")
        .body(body)
        .build()

    companion object {
        private val CLAUDE_SUCCESS = """
            {"model":"claude-test-actual","content":[{"type":"text","text":"클로드 요약"}],
             "usage":{"input_tokens":10,"output_tokens":5}}
        """.trimIndent()
        private val GEMINI_SUCCESS = """
            {"candidates":[{"content":{"parts":[{"text":"제미나이 요약"}],"role":"model"}}],
             "usageMetadata":{"promptTokenCount":10,"candidatesTokenCount":5},"modelVersion":"gemini-test-001"}
        """.trimIndent()
    }
}
