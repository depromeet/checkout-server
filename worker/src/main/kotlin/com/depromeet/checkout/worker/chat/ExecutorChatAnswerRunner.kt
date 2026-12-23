package com.depromeet.checkout.worker.chat

import com.depromeet.checkout.core.chat.ChatAnswerRunner
import com.depromeet.checkout.core.chat.ChatAnswerService
import com.depromeet.checkout.core.common.error.withoutForeignMessages
import org.slf4j.LoggerFactory
import java.time.Duration
import java.util.concurrent.ExecutorService
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * 채팅 답변을 같은 프로세스의 스레드에서 만든다. 동시에 만드는 수는 [concurrency] 를 넘지 않고, 넘은 답변은 칸이 빌 때까지 기다린다.
 * 기다리다 30초가 지나면 예약 작업이나 읽기가 그 답변을 실패로 끝내고, 차례가 와도 [ChatAnswerService.generate] 가 건너뛴다.
 * 종료 중이라 기다리던 답변이 칸을 받지 못하면 [ChatAnswerService.abandon] 으로 바로 실패로 끝낸다.
 */
class ExecutorChatAnswerRunner(
    private val service: ChatAnswerService,
    concurrency: Int,
    private val executor: ExecutorService,
) : ChatAnswerRunner {
    init {
        require(concurrency >= 1) { "동시 실행 수는 1 이상이다" }
    }

    private val slots = Semaphore(concurrency)

    override fun start(messageId: Long, attempt: Int) {
        executor.execute {
            try {
                slots.acquire()
            } catch (e: InterruptedException) {
                // 종료 중이라 칸을 받지 못했다. 30초를 기다리지 않고 실패로 끝낸 뒤 인터럽트 상태를 되돌린다.
                // 실패 로그는 ChatAnswerService.abandon 이 한 줄로 남긴다.
                abandon(messageId, attempt, e)
                Thread.currentThread().interrupt()
                return@execute
            }
            try {
                service.generate(messageId, attempt)
            } catch (e: Exception) {
                // 답변 행을 읽다 실패했거나 실패 기록까지 실패해 올라온 예외다. 이 답변은 30초 뒤 실패로 끝난다.
                // 예외 메시지에 질문 · 값이 섞일 수 있어 메시지를 뺀 스택으로 남긴다.
                log.error(
                    "답변 실행 중 예외가 올라와 실패로 기록하지 못했다: chatMessageId={}, attempt={}",
                    messageId,
                    attempt,
                    e.withoutForeignMessages(),
                )
            } finally {
                slots.release()
            }
        }
    }

    private fun abandon(messageId: Long, attempt: Int, cause: InterruptedException) {
        try {
            service.abandon(messageId, attempt, cause)
        } catch (e: Exception) {
            // 실패로 기록하지 못한 답변은 30초 뒤 실패로 끝난다. 예외 메시지에 값이 섞일 수 있어 메시지를 뺀 스택으로 남긴다.
            log.error(
                "실행하지 못한 답변을 실패로 기록하지 못했다: chatMessageId={}, attempt={}",
                messageId,
                attempt,
                e.withoutForeignMessages(),
            )
        }
    }

    /**
     * 새 실행을 받지 않고, 진행 중인 실행을 [wait] 만큼 기다린 뒤 멈춘다. 멈출 때 칸을 기다리던 답변은 바로 실패로 끝낸다.
     * [ExecutorService.shutdownNow] 뒤에는 기다리지 않으므로, 실패로 기록하기 전에 프로세스가 끝난 답변은 30초 뒤 실패로 끝난다.
     */
    fun shutdown(wait: Duration) {
        executor.shutdown()
        if (!executor.awaitTermination(wait.toMillis(), TimeUnit.MILLISECONDS)) executor.shutdownNow()
    }

    /** 애플리케이션이 멈출 때 Spring 이 부른다. */
    fun close() = shutdown(SHUTDOWN_WAIT)

    companion object {
        private val SHUTDOWN_WAIT: Duration = Duration.ofSeconds(10)
        private val log = LoggerFactory.getLogger(ExecutorChatAnswerRunner::class.java)
    }
}
