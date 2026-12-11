package com.depromeet.checkout.worker.job

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.common.awaitUntil
import com.depromeet.checkout.core.job.FakeJobQueue
import com.depromeet.checkout.core.job.FakeProcessingJobRepository
import com.depromeet.checkout.core.job.JobQueueException
import com.depromeet.checkout.core.job.processingJobService
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import java.time.Instant
import java.util.concurrent.Executors
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@ExtendWith(OutputCaptureExtension::class)
class JobReceiveLoopTest {
    private val clock = FixedClock(Instant.parse("2026-11-21T03:00:00Z"))
    private val jobQueue = FakeJobQueue()
    private val service = processingJobService(FakeProcessingJobRepository(), jobQueue, emptyList(), clock)
    private val receiver = JobReceiver(jobQueue, service, concurrency = 1, Executors.newVirtualThreadPerTaskExecutor())
    private val loop = JobReceiveLoop(receiver)

    @AfterEach
    fun tearDown() {
        loop.stop()
    }

    @Test
    fun `큐 받기가 실패하면 기다릴 초와 원인 종류만 WARN 으로 남긴다`(output: CapturedOutput) {
        jobQueue.receiveFailure = IllegalStateException("https://private.example/secret-path")

        loop.start()

        awaitUntil { "작업 큐 받기에 실패했다" in output.out }

        val line = output.out.lines().first { "작업 큐 받기에 실패했다" in it }
        assertTrue(" WARN " in line, line)
        assertTrue(
            line.endsWith("작업 큐 받기에 실패했다. 잠시 뒤 다시 받는다: retryAfterSeconds=5, cause=IllegalStateException"),
            line,
        )
        assertFalse("private.example" in output.out, output.out)
    }

    @Test
    fun `큐 구현이 감싼 실패면 감싸기 전 예외 종류를 원인으로 남긴다`(output: CapturedOutput) {
        // SQS 구현은 SDK 예외를 모두 JobQueueException 으로 감싼다. 감싼 종류만 남기면 키 오류와 연결 끊김을 가를 수 없다.
        jobQueue.receiveFailure = JobQueueException("작업 큐 receive 실패", UnsupportedOperationException())

        loop.start()

        awaitUntil { "작업 큐 받기에 실패했다" in output.out }
        val line = output.out.lines().first { "작업 큐 받기에 실패했다" in it }
        assertTrue(line.endsWith("retryAfterSeconds=5, cause=UnsupportedOperationException"), line)
    }
}
