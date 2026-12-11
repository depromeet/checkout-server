package com.depromeet.checkout.infra.external.llm.gemini

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.llm.EmbeddingRequest
import com.depromeet.checkout.core.llm.EmbeddingTask
import com.depromeet.checkout.core.llm.LlmError
import com.depromeet.checkout.infra.external.ObservationRecorder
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
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@ExtendWith(OutputCaptureExtension::class)
class GeminiEmbeddingClientTest {
    private val server = MockWebServer()
    private lateinit var client: GeminiEmbeddingClient

    @BeforeEach
    fun setUp() {
        server.start()
        client = clientWith(apiKey = "test-api-key", dimension = 3)
    }

    @AfterEach
    fun tearDown() {
        server.close()
    }

    @Test
    fun `벡터와 토큰 수를 돌려준다`() {
        server.enqueue(json(200, """{"embedding":{"values":[0.6,0.8,0.0]},"usageMetadata":{"promptTokenCount":12}}"""))

        val response = client.embed(EmbeddingRequest(EmbeddingTask.QUERY, "질문"))

        assertContentEquals(floatArrayOf(0.6f, 0.8f, 0f), response.vector)
        assertEquals("embedding-test", response.model)
        assertEquals(12, response.inputTokens)
    }

    @Test
    fun `응답에 토큰 수가 없으면 0 이다`() {
        server.enqueue(json(200, """{"embedding":{"values":[0.6,0.8,0.0]}}"""))

        val response = client.embed(EmbeddingRequest(EmbeddingTask.QUERY, "질문"))

        assertEquals(0, response.inputTokens)
    }

    @Test
    fun `모델 · 키 · 차원을 실어 보낸다`() {
        server.enqueue(json(200, """{"embedding":{"values":[0.6,0.8,0.0]}}"""))

        client.embed(EmbeddingRequest(EmbeddingTask.QUERY, "질문"))

        val recorded = server.takeRequest()
        assertEquals("/v1beta/models/embedding-test:embedContent", recorded.url.encodedPath)
        assertEquals("test-api-key", recorded.headers["x-goog-api-key"])
        val body = JsonMapper.builder().build().readTree(recorded.body!!.utf8())
        assertEquals(3, body.path("outputDimensionality").asInt())
    }

    @Test
    fun `질문은 검색 질문 접두어를 붙인다`() {
        server.enqueue(json(200, """{"embedding":{"values":[0.6,0.8,0.0]}}"""))

        client.embed(EmbeddingRequest(EmbeddingTask.QUERY, "성수동 카페"))

        assertEquals("task: search result | query: 성수동 카페", sentText())
    }

    @Test
    fun `저장물은 제목과 본문 형식으로 보내고 제목이 없으면 none 이다`() {
        server.enqueue(json(200, """{"embedding":{"values":[0.6,0.8,0.0]}}"""))
        server.enqueue(json(200, """{"embedding":{"values":[0.6,0.8,0.0]}}"""))

        client.embed(EmbeddingRequest(EmbeddingTask.DOCUMENT, "요약", title = "제목"))
        client.embed(EmbeddingRequest(EmbeddingTask.DOCUMENT, "메모"))

        assertEquals("title: 제목 | text: 요약", sentText())
        assertEquals("title: none | text: 메모", sentText())
    }

    @Test
    fun `벡터 차원이 다르면 연동 실패다`() {
        server.enqueue(json(200, """{"embedding":{"values":[0.6,0.8]}}"""))

        val e = assertFailsWith<AppException> { client.embed(EmbeddingRequest(EmbeddingTask.QUERY, "질문")) }

        assertEquals(LlmError.LLM_UNAVAILABLE, e.errorCode)
    }

    @Test
    fun `호출 한도 초과는 따로 구분한다`() {
        server.enqueue(json(429, """{"error":{"message":"quota"}}"""))

        val e = assertFailsWith<AppException> { client.embed(EmbeddingRequest(EmbeddingTask.QUERY, "질문")) }

        assertEquals(LlmError.LLM_RATE_LIMITED, e.errorCode)
        assertEquals("Gemini 임베딩 호출 한도를 넘었다: status=429", e.detail)
    }

    @Test
    fun `서버 오류는 연동 실패다`() {
        server.enqueue(json(500, """{"error":{"message":"boom"}}"""))

        val e = assertFailsWith<AppException> { client.embed(EmbeddingRequest(EmbeddingTask.QUERY, "질문")) }

        assertEquals(LlmError.LLM_UNAVAILABLE, e.errorCode)
    }

    @Test
    fun `키가 없으면 부르지 않고 연동 실패다`() {
        val noKey = clientWith(apiKey = "", dimension = 3)

        val e = assertFailsWith<AppException> { noKey.embed(EmbeddingRequest(EmbeddingTask.QUERY, "질문")) }

        assertEquals(LlmError.LLM_UNAVAILABLE, e.errorCode)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `질문 벡터는 질문용 타임아웃 안에 응답이 없으면 연동 실패다`() {
        server.enqueue(delayedVector(Duration.ofSeconds(1)))

        val e = assertFailsWith<AppException> { client.embed(EmbeddingRequest(EmbeddingTask.QUERY, "질문")) }

        assertEquals(LlmError.LLM_UNAVAILABLE, e.errorCode)
    }

    @Test
    fun `저장물 벡터는 질문용 타임아웃을 넘어도 응답 타임아웃 안이면 받는다`() {
        server.enqueue(delayedVector(Duration.ofSeconds(1)))

        val response = client.embed(EmbeddingRequest(EmbeddingTask.DOCUMENT, "요약"))

        assertContentEquals(floatArrayOf(0.6f, 0.8f, 0f), response.vector)
    }

    @Test
    fun `실패 경고는 상태 코드 · 사유를 키로 남긴다`(output: CapturedOutput) {
        server.enqueue(json(500, """{"error":{"message":"boom"}}"""))
        server.enqueue(json(200, """{"embedding":{"values":[0.6,0.8]}}"""))

        val error = assertFailsWith<AppException> { client.embed(EmbeddingRequest(EmbeddingTask.QUERY, "질문")) }
        val mismatch = assertFailsWith<AppException> { client.embed(EmbeddingRequest(EmbeddingTask.QUERY, "질문")) }

        assertEquals("Gemini 임베딩 호출이 실패했다: callFailReason=DIMENSION_MISMATCH, dimension=2", mismatch.detail)
        val warns = output.out.lines().filter { "Gemini 임베딩 호출 실패" in it }
        assertTrue(warns[0].endsWith("Gemini 임베딩 호출 실패: status=500"), warns[0])
        assertTrue(warns[1].endsWith("Gemini 임베딩 호출 실패: callFailReason=DIMENSION_MISMATCH, dimension=2"), warns[1])
        assertEquals("Gemini 임베딩 호출이 실패했다: status=500", error.detail)
    }

    private fun sentText(): String = JsonMapper.builder().build()
        .readTree(server.takeRequest().body!!.utf8())
        .at("/content/parts/0/text")
        .asString()

    @Test
    fun `호출을 트레이스 구간으로 남긴다`() {
        server.enqueue(json(200, """{"embedding":{"values":[0.6,0.8,0.0]},"usageMetadata":{"promptTokenCount":12}}"""))
        val recorder = ObservationRecorder()

        clientWith(
            apiKey = "test-api-key",
            dimension = 3,
            observationRegistry = recorder.registry,
        ).embed(EmbeddingRequest(EmbeddingTask.QUERY, "질문"))

        assertEquals(listOf(server.hostName), recorder.named("http.client.requests").map { it.value("client.name") })
    }

    private fun clientWith(
        apiKey: String,
        dimension: Int,
        observationRegistry: ObservationRegistry = ObservationRegistry.NOOP,
    ) = GeminiEmbeddingClient(
        GeminiProperties(
            apiKey = apiKey,
            baseUrl = server.url("/").toString().removeSuffix("/"),
            connectTimeout = Duration.ofMillis(500),
            readTimeout = Duration.ofSeconds(5),
            queryEmbeddingTimeout = Duration.ofMillis(300),
            embeddingModel = "embedding-test",
            embeddingDimension = dimension,
        ),
        observationRegistry = observationRegistry,
    )

    private fun delayedVector(delay: Duration): MockResponse = MockResponse.Builder()
        .code(200)
        .addHeader("Content-Type", "application/json")
        .headersDelay(delay.toMillis(), TimeUnit.MILLISECONDS)
        .body("""{"embedding":{"values":[0.6,0.8,0.0]}}""")
        .build()

    private fun json(code: Int, body: String): MockResponse = MockResponse.Builder()
        .code(code)
        .addHeader("Content-Type", "application/json")
        .body(body)
        .build()
}
