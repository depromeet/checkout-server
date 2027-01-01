package com.depromeet.checkout.infra.external.llm.gemini

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * Gemini 설정. 키는 환경변수 GEMINI_API_KEY 로만 받는다(docs/deployment.md).
 * 모델·응답 타임아웃은 application.yml 이 GEMINI_MODEL, LLM_TIMEOUT 으로, 임베딩 모델은 GEMINI_EMBEDDING_MODEL 로,
 * 질문 벡터 타임아웃은 GEMINI_QUERY_EMBEDDING_TIMEOUT 으로 채운다.
 * 키가 비어 있을 때의 처리는 [com.depromeet.checkout.infra.external.llm.LlmClientConfiguration] 이 프로필에 따라 정한다.
 */
@ConfigurationProperties("gemini")
data class GeminiProperties(
    val apiKey: String = "",
    val model: String = "gemini-3.5-flash-lite",
    val baseUrl: String = "https://generativelanguage.googleapis.com",
    val connectTimeout: Duration = Duration.ofSeconds(3),
    /**
     * 처리 작업의 가시성 제한 시간(JOB_VISIBILITY_TIMEOUT)이
     * 링크 수집 타임아웃 × 2 + LLM 타임아웃 × 2(Claude 소진 시 Gemini 재호출) + S3 올리기보다 길게 남도록 둔다.
     */
    val readTimeout: Duration = Duration.ofSeconds(60),
    /**
     * 채팅 질문 벡터(QUERY)의 응답 타임아웃. 저장물 벡터는 [readTimeout] 을 쓴다.
     * 질문 벡터 + 채팅 답변 LLM 타임아웃(`llm.chat-timeout`) × 2(Claude 소진 시 Gemini 재호출)가
     * 답변 실패 기준(`ChatAnswerService.STALE_AFTER`, 30초)보다 짧게 둔다.
     */
    val queryEmbeddingTimeout: Duration = Duration.ofSeconds(3),
    /** 저장물 · 질문 벡터 모델. 바꾸면 저장된 벡터와 비교할 수 없으므로 다시 만들어야 한다. */
    val embeddingModel: String = "gemini-embedding-2",
    /** 벡터 차원. 실험(docs/llm-evaluation.md 9절)에서 768로 정했다. */
    val embeddingDimension: Int = 768,
) {
    fun isConfigured(): Boolean = apiKey.isNotBlank()
}
