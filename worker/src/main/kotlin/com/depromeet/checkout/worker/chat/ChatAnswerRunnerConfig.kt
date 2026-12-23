package com.depromeet.checkout.worker.chat

import com.depromeet.checkout.core.chat.ChatAnswerService
import io.micrometer.context.ContextExecutorService
import io.micrometer.context.ContextSnapshotFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * 채팅 답변 실행기. `WORKER_ENABLED` 와 상관없이 켠다. 질문을 받은 API 프로세스가 커밋 뒤 바로 답변을 만들어야 해서다
 * (`docs/architecture.md` "채팅 · 저장물 구현 규칙").
 *
 * 실행기는 [start][ExecutorChatAnswerRunner.start] 를 부른 스레드의 관측 문맥을 답변 스레드로 넘긴다.
 * 트레이싱이 켜져 있으면 답변의 DB · 임베딩 · LLM 구간이 질문 요청의 트레이스 아래에 붙는다.
 */
@Configuration(proxyBeanMethods = false)
class ChatAnswerRunnerConfig {
    @Bean
    fun chatAnswerRunner(
        service: ChatAnswerService,
        @Value("\${chat.answer-concurrency}") concurrency: Int,
    ): ExecutorChatAnswerRunner = ExecutorChatAnswerRunner(service, concurrency, contextPropagatingExecutor())

    companion object {
        internal fun contextPropagatingExecutor(): ExecutorService = ContextExecutorService.wrap(
            Executors.newVirtualThreadPerTaskExecutor(),
            ContextSnapshotFactory.builder().build(),
        )
    }
}
