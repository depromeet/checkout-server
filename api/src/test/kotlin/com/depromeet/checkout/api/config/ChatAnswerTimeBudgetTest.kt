package com.depromeet.checkout.api.config

import com.depromeet.checkout.core.chat.ChatAnswerService
import org.junit.jupiter.api.Test
import org.springframework.boot.env.YamlPropertySourceLoader
import org.springframework.core.env.MutablePropertySources
import org.springframework.core.env.PropertySourcesPropertyResolver
import org.springframework.core.io.ClassPathResource
import java.time.Duration
import kotlin.test.assertTrue

/**
 * 답변 하나의 외부 호출 응답 타임아웃 합은 만드는 중인 답변을 실패로 끝내는 기준([ChatAnswerService.STALE_AFTER])보다 짧아야 한다
 * (`docs/architecture.md` 채팅 절). 질문 벡터 한 번 + 답변 LLM 두 번(Claude 소진 시 Gemini 재호출)이다.
 *
 * `application.yml` 의 기본값만 본다. 자리표시자(`${LLM_CHAT_TIMEOUT:PT12S}`)를 yml 소스만으로 풀어,
 * 테스트를 돌리는 환경의 환경변수가 결과를 바꾸지 않게 한다.
 */
class ChatAnswerTimeBudgetTest {
    @Test
    fun `질문 벡터 타임아웃 + 채팅 LLM 타임아웃 × 2 기본값이 30초 실패 기준보다 짧다`() {
        val queryEmbedding = defaultDuration("gemini.query-embedding-timeout")
        val chat = defaultDuration("llm.chat-timeout")

        val total = queryEmbedding + chat.multipliedBy(2)

        assertTrue(
            total < ChatAnswerService.STALE_AFTER,
            "질문 벡터 $queryEmbedding + 채팅 LLM $chat × 2 = $total 가 ${ChatAnswerService.STALE_AFTER} 보다 짧아야 한다",
        )
    }

    private fun defaultDuration(key: String): Duration {
        val sources = MutablePropertySources()
        YamlPropertySourceLoader().load(
            "application.yml",
            ClassPathResource("application.yml"),
        ).forEach(sources::addLast)
        return Duration.parse(PropertySourcesPropertyResolver(sources).getRequiredProperty(key))
    }
}
