package com.depromeet.checkout.infra.external.llm.claude

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.common.error.causeName
import com.depromeet.checkout.core.llm.LlmClient
import com.depromeet.checkout.core.llm.LlmError
import com.depromeet.checkout.core.llm.LlmRequest
import com.depromeet.checkout.core.llm.LlmResponse
import com.depromeet.checkout.infra.external.llm.LlmCreditExhaustedException
import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import io.micrometer.observation.ObservationRegistry
import org.slf4j.LoggerFactory
import org.springframework.http.MediaType
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import org.springframework.web.client.RestClientResponseException
import tools.jackson.databind.json.JsonMapper
import java.net.http.HttpClient
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

/**
 * Claude Messages API 텍스트 생성. Claude 응답 DTO 는 이 파일 밖으로 내보내지 않고 [LlmResponse] 로 바꿔 돌려준다.
 *
 * 크레딧·지출 한도 소진은 [LlmCreditExhaustedException] 으로 던져 다른 벤더로 넘길 수 있게 한다.
 * 판정은 Anthropic 오류 문서(platform.claude.com/docs/en/api/errors, /api/rate-limits)를 따른다.
 * - HTTP 402(오류 유형과 상관없이)
 * - 429 중 `error.details.error_code` 가 `enforced_spend_limit_reached`(등급별 월 지출 한도)
 * - 400 `invalid_request_error` 중 메시지가 [SPEND_LIMIT_MESSAGE_PREFIX] 로 시작하는 것(Console 에서 정한 지출 한도)
 * - 400 `invalid_request_error` 중 메시지에 [LOW_BALANCE_MESSAGE] 가 들어 있는 것(선불 잔액 부족).
 *   공식 문서에는 없고 알려진 응답 형태를 따른다. 실제 응답으로 확인하지 못했다
 *
 * 그 밖의 429 는 [LlmError.LLM_RATE_LIMITED], 나머지 실패는 [LlmError.LLM_UNAVAILABLE] 이다.
 * 프롬프트와 응답 원문은 로그·예외 메시지에 남기지 않는다. 실패는 상태 코드와 오류 종류만 남긴다.
 */
class ClaudeLlmClient(
    private val properties: ClaudeProperties,
    private val observationRegistry: ObservationRegistry = ObservationRegistry.NOOP,
) : LlmClient {
    /** 응답 타임아웃마다 하나씩 만든다. 기본값과 채팅 답변의 타임아웃 두 가지만 쓴다. */
    private val restClients = ConcurrentHashMap<Duration, RestClient>()

    private fun restClient(timeout: Duration?): RestClient = restClients.computeIfAbsent(
        timeout ?: properties.readTimeout,
    ) {
        RestClient.builder()
            .observationRegistry(observationRegistry)
            .requestFactory(
                JdkClientHttpRequestFactory(
                    HttpClient.newBuilder().connectTimeout(properties.connectTimeout).build(),
                ).apply { setReadTimeout(it) },
            )
            .build()
    }

    override fun generate(request: LlmRequest): LlmResponse {
        // local 에서는 키 없이도 뜬다(LlmClientConfiguration). 이때는 Claude 를 부르지 않고 실패시킨다.
        if (!properties.isConfigured()) throw unavailable("NO_API_KEY")
        val response = call {
            restClient(request.timeout).post()
                .uri("${properties.baseUrl}/v1/messages")
                .header(API_KEY_HEADER, properties.apiKey)
                .header(VERSION_HEADER, API_VERSION)
                .contentType(MediaType.APPLICATION_JSON)
                .body(ClaudeRequest.of(properties.model, request))
                .retrieve()
                .body(ClaudeResponse::class.java)
        } ?: throw unavailable("EMPTY_BODY")
        return response.toLlmResponse(properties.model) ?: throw unavailable("NO_TEXT_OR_USAGE")
    }

    /**
     * Claude 호출의 오류를 내부 예외로 바꾼다. 원인 예외는 붙이지 않는다. 원인의 메시지에 응답 본문이 들어 있어 에러 로그에 그대로 찍히기 때문이다.
     */
    private fun <T> call(block: () -> T): T = try {
        block()
    } catch (e: RestClientResponseException) {
        throw translate(e.statusCode.value(), ClaudeError.parse(e.responseBodyAsString))
    } catch (e: RestClientException) {
        throw unavailable(e)
    }

    /**
     * 로그는 값마다 키를 붙이고(`status`, `vendorType`, `vendorCode`), 예외 상세는 "<한국어 문장>: <같은 키>"로 담는다.
     * 상세 문장은 경보 · 대시보드가 찾는 로그 문구(`Claude 크레딧·지출 한도 소진` 등)와 겹치지 않게 쓴다.
     */
    private fun translate(status: Int, error: ClaudeError): RuntimeException {
        val reason = "status=$status, vendorType=${error.type}, vendorCode=${error.errorCode}"
        return when {
            isCreditExhausted(status, error) -> {
                // 경보 llm-credit-exhausted 가 이 문구를 조회한다(user-features.yaml). 문구를 바꾸면 경보도 고친다.
                log.warn(
                    "Claude 크레딧·지출 한도 소진: status={}, vendorType={}, vendorCode={}",
                    status,
                    error.type,
                    error.errorCode,
                )
                LlmCreditExhaustedException("Claude 크레딧·지출 한도가 소진됐다: $reason")
            }
            status == 429 -> {
                log.warn(
                    "Claude 호출 한도 초과: status={}, vendorType={}, vendorCode={}",
                    status,
                    error.type,
                    error.errorCode,
                )
                AppException(LlmError.LLM_RATE_LIMITED, "Claude 호출 한도를 넘었다: $reason")
            }
            else -> {
                log.warn("Claude 호출 실패: status={}, vendorType={}, vendorCode={}", status, error.type, error.errorCode)
                AppException(LlmError.LLM_UNAVAILABLE, "$FAILED: $reason")
            }
        }
    }

    private fun isCreditExhausted(status: Int, error: ClaudeError): Boolean = when (status) {
        402 -> true
        429 -> error.errorCode == SPEND_CAP_ERROR_CODE
        400 ->
            error.type == "invalid_request_error" &&
                error.message.let {
                    it != null &&
                        (
                            it.startsWith(SPEND_LIMIT_MESSAGE_PREFIX) ||
                                it.contains(LOW_BALANCE_MESSAGE, ignoreCase = true)
                            )
                }
        else -> false
    }

    /** 상태 코드 · 예외 없이 실패한 사유. 로그와 예외 상세에 `callFailReason` 키로 담는다. */
    private fun unavailable(callFailReason: String): AppException {
        log.warn("Claude 호출 실패: callFailReason={}", callFailReason)
        return AppException(LlmError.LLM_UNAVAILABLE, "$FAILED: callFailReason=$callFailReason")
    }

    /** 응답을 받지 못한 실패. 예외 메시지에 응답 본문이 들어 있어 종류만 `cause` 키로 담는다. */
    private fun unavailable(e: RestClientException): AppException {
        val cause = causeName(e)
        log.warn("Claude 호출 실패: cause={}", cause)
        return AppException(LlmError.LLM_UNAVAILABLE, "$FAILED: cause=$cause")
    }

    companion object {
        /** 실패 상세의 문장. 대시보드가 찾는 로그 문구 `Claude 호출 실패: `와 겹치지 않는다. */
        private const val FAILED = "Claude 호출이 실패했다"
        private const val API_KEY_HEADER = "x-api-key"
        private const val VERSION_HEADER = "anthropic-version"
        private const val API_VERSION = "2026-10-21"
        private const val SPEND_CAP_ERROR_CODE = "enforced_spend_limit_reached"
        private const val SPEND_LIMIT_MESSAGE_PREFIX = "You have reached your specified API usage limits"
        private const val LOW_BALANCE_MESSAGE = "credit balance is too low"
        private val log = LoggerFactory.getLogger(ClaudeLlmClient::class.java)
    }
}

/** 오류 본문에서 분류에 쓰는 값만 읽는다. [message] 는 판정에만 쓰고 로그·예외에 남기지 않는다. */
private data class ClaudeError(val type: String?, val errorCode: String?, val message: String?) {
    companion object {
        private val mapper = JsonMapper.builder().build()

        fun parse(body: String): ClaudeError = try {
            val error = mapper.readTree(body).path("error")
            ClaudeError(
                type = error.path("type").stringValue(null),
                errorCode = error.path("details").path("error_code").stringValue(null),
                message = error.path("message").stringValue(null),
            )
        } catch (e: RuntimeException) {
            ClaudeError(null, null, null)
        }
    }
}

@JsonInclude(JsonInclude.Include.NON_NULL)
private data class ClaudeRequest(
    val model: String,
    @get:JsonProperty("max_tokens") val maxTokens: Int,
    val system: String?,
    val messages: List<ClaudeMessage>,
) {
    companion object {
        /** 생각 토큰도 max_tokens 에 들어간다. 비스트리밍 요청의 권장 기본값에 맞춘다. */
        private const val MAX_TOKENS = 16_000

        fun of(model: String, request: LlmRequest) = ClaudeRequest(
            model = model,
            maxTokens = MAX_TOKENS,
            system = request.systemInstruction,
            messages = listOf(ClaudeMessage(role = "user", content = request.prompt)),
        )
    }
}

private data class ClaudeMessage(val role: String, val content: String)

@JsonIgnoreProperties(ignoreUnknown = true)
private data class ClaudeResponse(val model: String?, val content: List<ClaudeContentBlock>?, val usage: ClaudeUsage?) {
    /**
     * 텍스트 블록만 이어 붙인다(생각 블록은 버린다). 텍스트가 없어도(거절 등) 사용량이 있으면 빈 텍스트로 돌려줘 과금된 토큰이 기록되게 한다.
     * 텍스트도 사용량도 없으면 null.
     */
    fun toLlmResponse(requestedModel: String): LlmResponse? {
        val text = content.orEmpty().filter { it.type == "text" }.mapNotNull { it.text }.joinToString("")
        if (text.isEmpty() && usage == null) return null
        return LlmResponse(
            text = text,
            model = (model?.takeIf { it.isNotBlank() } ?: requestedModel).take(MODEL_MAX),
            // 요청의 전체 입력 토큰은 input_tokens 와 캐시 쓰기·읽기 토큰의 합이다(Anthropic Messages API 문서).
            inputTokens =
            (usage?.inputTokens ?: 0) + (usage?.cacheCreationInputTokens ?: 0) + (usage?.cacheReadInputTokens ?: 0),
            // 생각 토큰은 output_tokens 에 이미 들어 있다.
            outputTokens = usage?.outputTokens ?: 0,
        )
    }

    companion object {
        private const val MODEL_MAX = 50
    }
}

@JsonIgnoreProperties(ignoreUnknown = true)
private data class ClaudeContentBlock(val type: String?, val text: String?)

@JsonIgnoreProperties(ignoreUnknown = true)
private data class ClaudeUsage(
    @param:JsonProperty("input_tokens") val inputTokens: Int?,
    @param:JsonProperty("output_tokens") val outputTokens: Int?,
    @param:JsonProperty("cache_creation_input_tokens") val cacheCreationInputTokens: Int?,
    @param:JsonProperty("cache_read_input_tokens") val cacheReadInputTokens: Int?,
)
