package com.depromeet.checkout.infra.external.llm

import com.depromeet.checkout.core.llm.EmbeddingClient
import com.depromeet.checkout.core.llm.LlmClient
import com.depromeet.checkout.infra.external.llm.claude.ClaudeLlmClient
import com.depromeet.checkout.infra.external.llm.claude.ClaudeProperties
import com.depromeet.checkout.infra.external.llm.gemini.GeminiEmbeddingClient
import com.depromeet.checkout.infra.external.llm.gemini.GeminiLlmClient
import com.depromeet.checkout.infra.external.llm.gemini.GeminiProperties
import io.micrometer.observation.ObservationRegistry
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.env.Environment
import org.springframework.core.env.Profiles

/**
 * `LlmClient` 빈을 하나만 띄우고, 임베딩용 `EmbeddingClient`(Gemini) 빈을 띄운다. 어떤 구현을 띄울지는 채워진 키(ANTHROPIC_API_KEY, GEMINI_API_KEY)로 정한다.
 * - 둘 다 있으면 Claude → Gemini 로 넘어가는 [FallbackLlmClient]
 * - 하나만 있으면 그 벤더만 부른다. Claude 만 있으면 소진돼도 넘길 곳이 없어 연동 실패로 끝난다.
 *   비어 있는 키 이름을 WARN 으로 남긴다(키 값은 남기지 않는다)
 * - 둘 다 없으면 dev·prod 는 기동을 멈추고, 그 밖(local)은 경고만 남기고 떠서 LLM 호출만 실패한다
 *
 * 벤더 클라이언트는 빈으로 띄우지 않는다. 같은 타입의 빈이 여럿이면 `LlmService` 주입이 모호해지기 때문이다.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ClaudeProperties::class, GeminiProperties::class)
class LlmClientConfiguration {
    @Bean
    fun llmClient(
        claude: ClaudeProperties,
        gemini: GeminiProperties,
        environment: Environment,
        observationRegistry: ObjectProvider<ObservationRegistry>,
    ): LlmClient {
        val registry = observationRegistry.getIfAvailable { ObservationRegistry.NOOP }
        val claudeClient = ClaudeLlmClient(claude, registry)
        val geminiClient = GeminiLlmClient(gemini, registry)
        return when {
            claude.isConfigured() && gemini.isConfigured() -> FallbackLlmClient(
                primary = claudeClient,
                fallback = geminiClient,
            )
            claude.isConfigured() -> {
                log.warn("GEMINI_API_KEY 가 비어 있다. Claude 만 쓰고 Claude 크레딧이 소진돼도 Gemini 로 넘어가지 않는다")
                // 소진 예외를 infra 밖으로 내보내지 않도록 대체 벤더 없이 감싼다.
                FallbackLlmClient(primary = claudeClient, fallback = null)
            }
            gemini.isConfigured() -> {
                log.warn("ANTHROPIC_API_KEY 가 비어 있다. Claude 없이 Gemini 만 쓴다")
                geminiClient
            }
            else -> {
                check(!environment.acceptsProfiles(Profiles.of("dev | prod"))) {
                    "LLM API 키가 모두 비어 있다. ANTHROPIC_API_KEY 나 GEMINI_API_KEY 를 넣는다"
                }
                log.warn("ANTHROPIC_API_KEY, GEMINI_API_KEY 가 모두 비어 있다. LLM 호출은 실패한다")
                FallbackLlmClient(primary = claudeClient, fallback = geminiClient)
            }
        }
    }

    /**
     * 임베딩은 Gemini 만 쓴다. 키가 없어도 뜨고, 호출만 실패한다(저장물은 벡터를 만들지 못해 정리 실패가 된다).
     */
    @Bean
    fun embeddingClient(
        gemini: GeminiProperties,
        observationRegistry: ObjectProvider<ObservationRegistry>,
    ): EmbeddingClient {
        if (!gemini.isConfigured()) log.warn("GEMINI_API_KEY 가 비어 있다. 임베딩 호출은 실패한다")
        return GeminiEmbeddingClient(gemini, observationRegistry.getIfAvailable { ObservationRegistry.NOOP })
    }

    companion object {
        private val log = LoggerFactory.getLogger(LlmClientConfiguration::class.java)
    }
}
