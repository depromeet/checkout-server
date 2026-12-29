package com.depromeet.checkout.worker.job

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.common.awaitUntil
import com.depromeet.checkout.core.job.FakeJobQueue
import com.depromeet.checkout.core.job.FakeProcessingJobRepository
import com.depromeet.checkout.core.job.JobHandler
import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobResult
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.job.processingJobService
import io.micrometer.observation.Observation
import io.micrometer.observation.ObservationHandler
import io.micrometer.observation.ObservationRegistry
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@ExtendWith(OutputCaptureExtension::class)
class JobReceiverTest {
    private val clock = FixedClock(Instant.parse("2026-11-21T03:00:00Z"))
    private val jobRepository = FakeProcessingJobRepository()
    private val jobQueue = FakeJobQueue()
    private val handler = BlockingHandler()
    private val service = processingJobService(jobRepository, jobQueue, listOf(handler), clock)
    private val executor = Executors.newVirtualThreadPerTaskExecutor()

    @AfterEach
    fun tearDown() {
        handler.release()
        executor.shutdownNow()
        // 끝나기를 기다리지 않으면 늦게 찍힌 로그가 다음 테스트의 출력에 섞인다.
        assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS), "작업이 5초 안에 끝나지 않았다")
    }

    @Test
    fun `작업 하나를 작업 번호가 붙은 처리 구간으로 남긴다`() {
        handler.release()
        val stopped = CopyOnWriteArrayList<Observation.Context>()
        val registry = ObservationRegistry.create().apply {
            observationConfig().observationHandler(
                object : ObservationHandler<Observation.Context> {
                    override fun supportsContext(context: Observation.Context) = true

                    override fun onStop(context: Observation.Context) {
                        stopped += context
                    }
                },
            )
        }
        val jobId = jobRepository.create(
            ProcessingJob.create(1L, JobType.ANALYZE, JobReason.INITIAL, clock.instant()),
        )!!.id!!
        service.publish(jobId)

        JobReceiver(jobQueue, service, concurrency = 1, executor, observationRegistry = registry).pollOnce()

        awaitUntil { stopped.any { it.name == "job.process" } }
        val process = stopped.single { it.name == "job.process" }
        assertEquals(jobId.toString(), process.highCardinalityKeyValues.single { it.key == "job.id" }.value)
    }

    @Test
    fun `비어 있는 처리 칸 수만큼만 받는다`() {
        publishJobs(5)
        val receiver = JobReceiver(jobQueue, service, concurrency = 2, executor)

        val received = receiver.pollOnce()

        assertEquals(2, received)
        assertEquals(listOf(2), jobQueue.receiveRequests)
    }

    @Test
    fun `처리 칸이 모두 차 있으면 받지 않는다`() {
        publishJobs(5)
        val receiver = JobReceiver(jobQueue, service, concurrency = 2, executor)
        receiver.pollOnce()

        val received = receiver.pollOnce()

        assertEquals(0, received)
        assertEquals(listOf(2), jobQueue.receiveRequests)
    }

    @Test
    fun `받은 메시지가 처리 칸보다 적으면 남은 칸에 다시 받는다`() {
        publishJobs(1)
        val receiver = JobReceiver(jobQueue, service, concurrency = 3, executor)
        receiver.pollOnce()

        receiver.pollOnce()

        assertEquals(listOf(3, 2), jobQueue.receiveRequests)
    }

    @Test
    fun `처리가 끝나면 그 칸에 다시 받는다`() {
        publishJobs(5)
        val receiver = JobReceiver(jobQueue, service, concurrency = 2, executor)
        receiver.pollOnce()
        handler.release()
        awaitUntil { jobQueue.deleted.size == 2 }

        val received = receiver.pollOnce()

        assertEquals(2, received)
    }

    @Test
    fun `한 번에 10개보다 많이 받지 않는다`() {
        publishJobs(20)
        val receiver = JobReceiver(jobQueue, service, concurrency = 20, executor)

        receiver.pollOnce()

        assertEquals(listOf(10), jobQueue.receiveRequests)
    }

    @Test
    fun `처리에서 올라온 예외는 메시지를 뺀 스택을 붙여 ERROR 로 남긴다`(output: CapturedOutput) {
        publishJobs(1)
        jobRepository.startFailure = IllegalStateException("https://private.example/secret-path")
        val receiver = JobReceiver(jobQueue, service, concurrency = 1, executor)

        receiver.pollOnce()
        awaitUntil { "실행기로 올라왔다" in output.out }

        val line = output.out.lines().single { "실행기로 올라왔다" in it }
        assertTrue(" ERROR " in line, line)
        assertTrue(line.endsWith("작업 처리 중 예외가 실행기로 올라왔다. 메시지는 큐가 다시 보낸다: jobId=1"), line)
        awaitUntil { "java.lang.IllegalStateException" in output.out }
        assertFalse("private.example" in output.out, output.out)
        assertEquals(1, jobQueue.inFlight.size)
        executor.shutdown()
        assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS))
        assertFalse("작업 처리 구간에서 예외가 났다" in output.out, output.out)
    }

    @Test
    fun `실행기로 올라온 예외의 ERROR 줄은 처리 구간 안에서 남겨 같은 트레이스로 찾을 수 있다`() {
        // 운영에서는 구간이 열린 동안 traceId 가 MDC 에 붙는다. 여기서는 구간 이름을 MDC 에 넣어 같은 일을 흉내 낸다.
        val registry = ObservationRegistry.create().apply {
            observationConfig().observationHandler(
                object : ObservationHandler<Observation.Context> {
                    override fun supportsContext(context: Observation.Context) = true

                    override fun onScopeOpened(context: Observation.Context) = MDC.put(SPAN_MDC_KEY, context.name)

                    override fun onScopeClosed(context: Observation.Context) = MDC.remove(SPAN_MDC_KEY)
                },
            )
        }
        val logger = LoggerFactory.getLogger(JobReceiver::class.java) as Logger
        // 이벤트의 MDC 는 처음 읽는 스레드에서 채워진다. 남긴 스레드에서 바로 고정해, 테스트 스레드가 읽을 때 비지 않게 한다.
        val events = object : ListAppender<ILoggingEvent>() {
            override fun append(event: ILoggingEvent) {
                event.prepareForDeferredProcessing()
                super.append(event)
            }
        }.apply { start() }
        logger.addAppender(events)
        publishJobs(1)
        jobRepository.startFailure = IllegalStateException("저장소 오류")

        try {
            JobReceiver(jobQueue, service, concurrency = 1, executor, observationRegistry = registry).pollOnce()
            awaitUntil { events.list.any { it.level == Level.ERROR } }
        } finally {
            logger.detachAppender(events)
        }

        val error = events.list.single { it.level == Level.ERROR }
        assertEquals("job.process", error.mdcPropertyMap[SPAN_MDC_KEY])
    }

    @Test
    fun `처리 구간 자체가 던진 예외도 메시지를 뺀 스택을 붙여 ERROR 로 남긴다`(output: CapturedOutput) {
        val registry = ObservationRegistry.create().apply {
            observationConfig().observationHandler(
                object : ObservationHandler<Observation.Context> {
                    override fun supportsContext(context: Observation.Context) = true

                    override fun onStart(context: Observation.Context) =
                        throw IllegalStateException("https://private.example/secret-path")
                },
            )
        }
        publishJobs(1)

        JobReceiver(jobQueue, service, concurrency = 1, executor, observationRegistry = registry).pollOnce()
        awaitUntil { "작업 처리 구간에서 예외가 났다" in output.out }

        val line = output.out.lines().single { "작업 처리 구간에서 예외가 났다" in it }
        assertTrue(" ERROR " in line, line)
        assertTrue(line.endsWith("작업 처리 구간에서 예외가 났다. 메시지는 큐가 다시 보낸다: jobId=1"), line)
        assertFalse("실행기로 올라왔다" in output.out, output.out)
        awaitUntil { "java.lang.IllegalStateException" in output.out }
        assertFalse("private.example" in output.out, output.out)
        assertEquals(1, jobQueue.inFlight.size)
    }

    private fun publishJobs(count: Int) = repeat(count) {
        val job = jobRepository.create(
            ProcessingJob.create(it + 1L, JobType.ANALYZE, JobReason.INITIAL, clock.instant()),
        )!!
        service.publish(job.id!!)
    }

    /** 놓아줄 때까지 수행을 붙잡아 처리 칸을 차지하게 한다. */
    private class BlockingHandler : JobHandler {
        private val latch = CountDownLatch(1)
        override val jobType = JobType.ANALYZE

        fun release() = latch.countDown()

        override fun handle(job: ProcessingJob): JobResult {
            latch.await()
            return JobResult.NOTHING
        }
    }

    companion object {
        private const val SPAN_MDC_KEY = "observation"
    }
}
