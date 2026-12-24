package com.depromeet.checkout.worker.chat

import io.micrometer.observation.Observation
import io.micrometer.observation.ObservationHandler
import io.micrometer.observation.ObservationRegistry
import org.junit.jupiter.api.Test
import java.util.concurrent.TimeUnit
import kotlin.test.assertSame

class ChatAnswerRunnerConfigTest {
    // 운영에서는 넘겨받은 관측 아래에서 답변의 DB · 임베딩 · LLM 구간이 만들어져 질문 요청의 트레이스에 붙는다.
    @Test
    fun `답변 실행기는 작업을 맡긴 스레드의 관측을 답변 스레드로 넘긴다`() {
        val registry = ObservationRegistry.create().apply {
            observationConfig().observationHandler(
                object : ObservationHandler<Observation.Context> {
                    override fun supportsContext(context: Observation.Context) = true
                },
            )
        }
        val executor = ChatAnswerRunnerConfig.contextPropagatingExecutor()
        val request = Observation.start("http.server.requests", registry)

        val seen = request.openScope().use { executor.submit<Observation?> { registry.currentObservation } }

        assertSame(request, seen.get(5, TimeUnit.SECONDS))
        request.stop()
        executor.shutdownNow()
    }
}
