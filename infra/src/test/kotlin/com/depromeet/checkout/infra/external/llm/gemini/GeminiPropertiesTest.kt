package com.depromeet.checkout.infra.external.llm.gemini

import org.junit.jupiter.api.Test
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource
import java.time.Duration
import kotlin.test.assertEquals

/**
 * `application.yml` 의 `gemini.query-embedding-timeout`(GEMINI_QUERY_EMBEDDING_TIMEOUT) 이 [GeminiProperties.queryEmbeddingTimeout] 으로
 * 들어가는지 본다. 클래스 기본값도 3초라, 키 이름이 어긋나면 설정을 바꿔도 조용히 기본값을 쓴다.
 */
class GeminiPropertiesTest {
    @Test
    fun `질문 벡터 타임아웃 설정을 읽는다`() {
        val source = MapConfigurationPropertySource(mapOf("gemini.query-embedding-timeout" to "PT7S"))

        val properties = Binder(source).bind("gemini", GeminiProperties::class.java).get()

        assertEquals(Duration.ofSeconds(7), properties.queryEmbeddingTimeout)
    }
}
