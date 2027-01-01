package com.depromeet.checkout.infra.external.llm.claude

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * Claude 설정. 키는 환경변수 ANTHROPIC_API_KEY 로만 받는다(docs/deployment.md).
 * 모델·응답 타임아웃은 application.yml 이 ANTHROPIC_MODEL, LLM_TIMEOUT 으로 채운다.
 * 키가 비어 있을 때의 처리는 [com.depromeet.checkout.infra.external.llm.LlmClientConfiguration] 이 프로필에 따라 정한다.
 */
@ConfigurationProperties("anthropic")
data class ClaudeProperties(
    val apiKey: String = "",
    val model: String = "claude-haiku-5-5",
    val baseUrl: String = "https://api.anthropic.com",
    val connectTimeout: Duration = Duration.ofSeconds(3),
    /**
     * 처리 작업의 가시성 제한 시간(JOB_VISIBILITY_TIMEOUT)이
     * 링크 수집 타임아웃 × 2 + LLM 타임아웃 × 2(Claude 소진 시 Gemini 재호출) + S3 올리기보다 길게 남도록 둔다.
     */
    val readTimeout: Duration = Duration.ofSeconds(60),
) {
    fun isConfigured(): Boolean = apiKey.isNotBlank()
}
