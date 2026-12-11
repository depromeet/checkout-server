package com.depromeet.checkout.infra.external.llm.gemini

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.common.error.causeName
import com.depromeet.checkout.core.llm.EmbeddingClient
import com.depromeet.checkout.core.llm.EmbeddingRequest
import com.depromeet.checkout.core.llm.EmbeddingResponse
import com.depromeet.checkout.core.llm.EmbeddingTask
import com.depromeet.checkout.core.llm.LlmError
import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import io.micrometer.observation.ObservationRegistry
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import org.springframework.web.client.RestClientResponseException
import java.net.http.HttpClient
import java.time.Duration

/**
 * Gemini API(embedContent) 임베딩. `gemini-embedding-2` 는 `taskType` 대신 문장 앞 접두어로 용도를 알린다
 * (저장물 `title: … | text: …`, 질문 `task: search result | query: …`). 형식은 실험(docs/llm-evaluation.md 9절)과 같다.
 *
 * 응답 타임아웃은 저장물 벡터가 [GeminiProperties.readTimeout], 채팅 질문 벡터가 [GeminiProperties.queryEmbeddingTimeout] 이다.
 * 받은 벡터 차원이 설정과 다르면 실패로 본다. 응답에 토큰 수(`usageMetadata.promptTokenCount`)가 없으면 0 으로 돌려준다.
 * 보낸 문장과 응답 원문은 로그 · 예외 메시지에 남기지 않는다.
 */
class GeminiEmbeddingClient(
    private val properties: GeminiProperties,
    private val observationRegistry: ObservationRegistry = ObservationRegistry.NOOP,
) : EmbeddingClient {
    private val httpClient: HttpClient = HttpClient.newBuilder().connectTimeout(properties.connectTimeout).build()

    /** 저장물 벡터(정리 작업)용. */
    private val documentClient: RestClient = restClient(properties.readTimeout)

    /** 채팅 질문 벡터용. 답변 하나의 시간 안에 들도록 짧게 둔다([GeminiProperties.queryEmbeddingTimeout]). */
    private val queryClient: RestClient = restClient(properties.queryEmbeddingTimeout)

    private fun restClient(readTimeout: Duration): RestClient = RestClient.builder()
        .observationRegistry(observationRegistry)
        .requestFactory(JdkClientHttpRequestFactory(httpClient).apply { setReadTimeout(readTimeout) })
        .build()

    override fun embed(request: EmbeddingRequest): EmbeddingResponse {
        if (!properties.isConfigured()) throw unavailable("NO_API_KEY")
        val restClient = when (request.task) {
            EmbeddingTask.DOCUMENT -> documentClient
            EmbeddingTask.QUERY -> queryClient
        }
        val response = call {
            restClient.post()
                .uri("${properties.baseUrl}/v1beta/models/{model}:embedContent", properties.embeddingModel)
                .header(API_KEY_HEADER, properties.apiKey)
                .contentType(MediaType.APPLICATION_JSON)
                .body(
                    EmbedRequest(
                        content = EmbedContent(listOf(EmbedPart(textOf(request)))),
                        outputDimensionality = properties.embeddingDimension,
                    ),
                )
                .retrieve()
                .body(EmbedResponse::class.java)
        } ?: throw unavailable("EMPTY_BODY")
        val values = response.embedding?.values ?: throw unavailable("NO_VECTOR")
        if (values.size != properties.embeddingDimension) {
            log.warn("Gemini 임베딩 호출 실패: callFailReason={}, dimension={}", DIMENSION_MISMATCH, values.size)
            throw AppException(
                LlmError.LLM_UNAVAILABLE,
                "$FAILED: callFailReason=$DIMENSION_MISMATCH, dimension=${values.size}",
            )
        }
        return EmbeddingResponse(
            vector = FloatArray(values.size) { values[it] },
            model = properties.embeddingModel,
            inputTokens = response.usageMetadata?.promptTokenCount ?: 0,
        )
    }

    private fun textOf(request: EmbeddingRequest): String = when (request.task) {
        EmbeddingTask.DOCUMENT -> "title: ${request.title?.takeIf {
            it.isNotBlank()
        } ?: "none"} | text: ${request.text}"
        EmbeddingTask.QUERY -> "task: search result | query: ${request.text}"
    }

    /** 원인 예외는 붙이지 않는다. 원인의 메시지에 Gemini 응답 본문이 들어 있다([GeminiLlmClient] 와 같은 이유). */
    private fun <T> call(block: () -> T): T = try {
        block()
    } catch (e: RestClientResponseException) {
        val status = e.statusCode.value()
        if (status == HttpStatus.TOO_MANY_REQUESTS.value()) {
            log.warn("Gemini 임베딩 호출 한도 초과: status={}", status)
            throw AppException(LlmError.LLM_RATE_LIMITED, "Gemini 임베딩 호출 한도를 넘었다: status=$status")
        }
        throw unavailable(status)
    } catch (e: RestClientException) {
        throw unavailable(e)
    }

    /** 상태 코드 · 예외 없이 실패한 사유. 로그와 예외 상세에 `callFailReason` 키로 담는다. */
    private fun unavailable(callFailReason: String): AppException {
        log.warn("Gemini 임베딩 호출 실패: callFailReason={}", callFailReason)
        return AppException(LlmError.LLM_UNAVAILABLE, "$FAILED: callFailReason=$callFailReason")
    }

    /** 응답을 받지 못한 실패. 예외 메시지에 응답 본문이 들어 있어 종류만 `cause` 키로 담는다. */
    private fun unavailable(e: RestClientException): AppException {
        val cause = causeName(e)
        log.warn("Gemini 임베딩 호출 실패: cause={}", cause)
        return AppException(LlmError.LLM_UNAVAILABLE, "$FAILED: cause=$cause")
    }

    /** 상태 코드로 끝난 실패(429 제외). */
    private fun unavailable(status: Int): AppException {
        log.warn("Gemini 임베딩 호출 실패: status={}", status)
        return AppException(LlmError.LLM_UNAVAILABLE, "$FAILED: status=$status")
    }

    companion object {
        /** 실패 상세의 문장. 대시보드가 찾는 로그 문구 `Gemini 임베딩 호출 실패: `와 겹치지 않는다. */
        private const val FAILED = "Gemini 임베딩 호출이 실패했다"
        private const val DIMENSION_MISMATCH = "DIMENSION_MISMATCH"
        private const val API_KEY_HEADER = "x-goog-api-key"
        private val log = LoggerFactory.getLogger(GeminiEmbeddingClient::class.java)
    }
}

private data class EmbedRequest(val content: EmbedContent, val outputDimensionality: Int)

private data class EmbedContent(val parts: List<EmbedPart>)

private data class EmbedPart(val text: String)

@JsonIgnoreProperties(ignoreUnknown = true)
private data class EmbedResponse(val embedding: EmbedValues?, val usageMetadata: EmbedUsage?)

@JsonIgnoreProperties(ignoreUnknown = true)
private data class EmbedValues(val values: List<Float>?)

@JsonIgnoreProperties(ignoreUnknown = true)
private data class EmbedUsage(val promptTokenCount: Int?)
