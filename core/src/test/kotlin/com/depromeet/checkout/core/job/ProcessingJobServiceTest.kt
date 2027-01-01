package com.depromeet.checkout.core.job

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.link.LinkError
import com.depromeet.checkout.core.llm.LlmError
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import java.time.Duration
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@ExtendWith(OutputCaptureExtension::class)
class ProcessingJobServiceTest {
    private val clock = FixedClock(Instant.parse("2026-11-21T03:00:00Z"))
    private val jobRepository = FakeProcessingJobRepository()
    private val jobQueue = FakeJobQueue()
    private val handler = StubHandler()
    private val settings = ProcessingJobSettings(
        maxAttempts = 3,
        runningTimeout = Duration.ofMinutes(5),
        republishAfter = Duration.ofMinutes(10),
        republishBatchSize = 100,
        retryDelay = Duration.ofSeconds(30),
        waitingInFlight = 6,
    )
    private val service = ProcessingJobService(
        jobRepository,
        jobQueue,
        listOf(handler),
        JobCompletionService(jobRepository, clock),
        settings,
        clock,
    )

    @Test
    fun `발행하면 큐에 작업 ID 를 보내고 QUEUED 가 된다`() {
        val job = newJob()

        service.publish(job.id!!)

        assertEquals(listOf(job.id), jobQueue.published)
        assertEquals(JobStatus.QUEUED, statusOf(job))
    }

    @Test
    fun `수행에 성공하면 결과를 저장하고 DONE 이 되며 메시지를 지운다`() {
        val job = publishedJob()

        service.process(jobQueue.receive(1).single())

        assertEquals(JobStatus.DONE, statusOf(job))
        assertEquals(1, handler.saved)
        assertTrue(jobQueue.inFlight.isEmpty())
    }

    @Test
    fun `재시도할 수 있는 실패면 QUEUED 로 돌리고 메시지를 지우지 않는다`() {
        val job = publishedJob()
        handler.failure = jobFailure("LINK_TIMEOUT", retryable = true)

        service.process(jobQueue.receive(1).single())

        val saved = jobRepository.findById(job.id!!)!!
        assertEquals(JobStatus.QUEUED, saved.status)
        assertEquals("LINK_TIMEOUT", saved.lastErrorCode)
        assertEquals(1, jobQueue.inFlight.size)
    }

    @Test
    fun `재시도할 수 있는 실패면 재시도 대기 뒤에 다시 받도록 큐에 알린다`() {
        publishedJob()
        handler.failure = jobFailure("LINK_TIMEOUT", retryable = true)
        val message = jobQueue.receive(1).single()

        service.process(message)

        assertEquals(listOf(message to settings.retryDelay), jobQueue.retryRequests)
    }

    @Test
    fun `다시 받을 시점을 바꾸지 못해도 작업은 다시 시도할 차례로 남는다`() {
        val job = publishedJob()
        handler.failure = jobFailure("LINK_TIMEOUT", retryable = true)
        jobQueue.retryLaterFailure = JobQueueException("작업 큐 재시도 예약 실패", IllegalStateException())

        service.process(jobQueue.receive(1).single())

        assertEquals(JobStatus.QUEUED, statusOf(job))
        assertEquals(1, jobQueue.inFlight.size)
    }

    @Test
    fun `시도 횟수 상한에 닿은 실패는 다시 받도록 알리지 않는다`() {
        publishedJob()
        handler.failure = jobFailure("LINK_TIMEOUT", retryable = true)

        repeat(settings.maxAttempts) {
            service.process(jobQueue.receive(1).single())
            jobQueue.redeliver()
        }

        assertEquals(settings.maxAttempts - 1, jobQueue.retryRequests.size)
    }

    @Test
    fun `재시도할 수 없는 실패면 FAILED 로 끝내고 메시지를 지운다`() {
        val job = publishedJob()
        handler.failure = jobFailure("LINK_NOT_FOUND", retryable = false)

        service.process(jobQueue.receive(1).single())

        assertEquals(JobStatus.FAILED, statusOf(job))
        assertTrue(jobQueue.inFlight.isEmpty())
    }

    @Test
    fun `시도 횟수 상한에 닿으면 재시도할 수 있는 실패라도 FAILED 로 끝낸다`() {
        val job = publishedJob()
        handler.failure = jobFailure("LINK_TIMEOUT", retryable = true)

        repeat(settings.maxAttempts) {
            service.process(jobQueue.receive(1).single())
            jobQueue.redeliver()
        }

        val saved = jobRepository.findById(job.id!!)!!
        assertEquals(JobStatus.FAILED, saved.status)
        assertEquals(settings.maxAttempts, saved.attemptCount)
    }

    @Test
    fun `예상하지 못한 예외는 재시도할 수 있는 실패로 기록한다`() {
        val job = publishedJob()
        handler.unexpected = IllegalStateException("boom")

        service.process(jobQueue.receive(1).single())

        val saved = jobRepository.findById(job.id!!)!!
        assertEquals(JobStatus.QUEUED, saved.status)
        assertEquals(JobServiceError.JOB_UNEXPECTED_ERROR.name, saved.lastErrorCode)
    }

    @Test
    fun `같은 메시지가 두 번 오면 한 번만 수행하고 나머지는 지운다`() {
        val job = publishedJob()
        jobQueue.publish(job.id!!)
        val (first, second) = jobQueue.receive(2)

        service.process(first)
        service.process(second)

        assertEquals(1, handler.calls)
        assertEquals(JobStatus.DONE, statusOf(job))
        assertTrue(jobQueue.inFlight.isEmpty())
    }

    @Test
    fun `차례가 지난 실행이 늦게 끝나면 결과를 저장하지 않는다`() {
        val job = publishedJob()
        val message = jobQueue.receive(1).single()
        handler.duringHandle = {
            // 실행이 멈춘 것으로 보일 만큼 시간이 지나 다른 워커가 같은 작업을 다시 잡는다.
            clock.advance(settings.runningTimeout.plusSeconds(1))
            jobRepository.start(job.id!!, clock.instant().minus(settings.runningTimeout), clock.instant())
        }

        service.process(message)

        assertEquals(0, handler.saved)
        val saved = jobRepository.findById(job.id!!)!!
        assertEquals(JobStatus.RUNNING, saved.status)
        assertEquals(2, saved.attemptCount)
    }

    @Test
    fun `수행 구현이 없는 작업 종류는 FAILED 로 끝낸다`() {
        val job = jobRepository.create(ProcessingJob.create(1, JobType.EMBED, JobReason.INITIAL, clock.instant()))!!
        service.publish(job.id!!)

        service.process(jobQueue.receive(1).single())

        val saved = jobRepository.findById(job.id)!!
        assertEquals(JobStatus.FAILED, saved.status)
        assertEquals(JobServiceError.JOB_HANDLER_MISSING.name, saved.lastErrorCode)
    }

    @Test
    fun `오래 대기 중인 작업과 멈춘 작업을 다시 발행한다`() {
        val notPublished = newJob()
        val lost = publishedJob()
        val stuck = publishedJob()
        jobRepository.start(stuck.id!!, clock.instant(), clock.instant())
        clock.advance(settings.republishAfter.plusSeconds(1))
        val fresh = newJob()
        jobQueue.published.clear()

        val count = service.republishStale()

        assertEquals(3, count)
        assertEquals(setOf(notPublished.id, lost.id, stuck.id), jobQueue.published.toSet())
        assertEquals(JobStatus.QUEUED, statusOf(notPublished))
        assertEquals(JobStatus.PENDING, statusOf(fresh))
    }

    @Test
    fun `다시 발행한 대기 작업은 다음 주기에 또 발행하지 않는다`() {
        val notPublished = newJob()
        val lost = publishedJob()
        clock.advance(settings.republishAfter.plusSeconds(1))
        service.republishStale()
        jobQueue.published.clear()
        clock.advance(Duration.ofMinutes(5))

        val count = service.republishStale()

        assertEquals(0, count)
        assertEquals(emptyList(), jobQueue.published)
        assertEquals(JobStatus.QUEUED, statusOf(notPublished))
        assertEquals(JobStatus.QUEUED, statusOf(lost))
    }

    @Test
    fun `다시 발행한 대기 작업도 재발행 대기 시간이 또 지나면 다시 발행한다`() {
        val lost = publishedJob()
        clock.advance(settings.republishAfter.plusSeconds(1))
        service.republishStale()
        jobQueue.published.clear()
        clock.advance(settings.republishAfter.plusSeconds(1))

        service.republishStale()

        assertEquals(listOf(lost.id), jobQueue.published)
    }

    @Test
    fun `재발행 로그는 다시 발행한 대기 작업과 멈춘 실행 중 작업의 번호를 남긴다`(output: CapturedOutput) {
        val notPublished = newJob()
        val stuck = publishedJob()
        jobRepository.start(stuck.id!!, clock.instant(), clock.instant())
        clock.advance(settings.republishAfter.plusSeconds(1))

        service.republishStale()

        val line = output.lineWith("멈춘 작업을 다시 발행했다")
        assertTrue(line.endsWith("count=2, jobIds=${listOf(notPublished.id, stuck.id)}"), line)
    }

    @Test
    fun `다시 발행하지 못한 작업은 빼고 나머지는 발행해 로그에 남긴다`(output: CapturedOutput) {
        val failing = publishedJob()
        val other = publishedJob()
        clock.advance(settings.republishAfter.plusSeconds(1))
        jobQueue.onPublish = { if (it == failing.id) throw RuntimeException("큐 장애") }

        val count = service.republishStale()

        assertEquals(1, count)
        val failed = output.lineWith("멈춘 작업을 다시 발행하지 못했다")
        assertTrue(" WARN " in failed, failed)
        assertTrue(
            failed.endsWith("jobId=${failing.id}, savedItemId=${failing.savedItemId}, cause=RuntimeException"),
            failed,
        )
        assertTrue(output.lineWith("멈춘 작업을 다시 발행했다").endsWith("count=1, jobIds=${listOf(other.id)}"))
    }

    @Test
    fun `다시 발행하지 못한 로그는 원인이 AppException 이면 에러 코드 이름을 남긴다`(output: CapturedOutput) {
        val failing = publishedJob()
        clock.advance(settings.republishAfter.plusSeconds(1))
        jobQueue.onPublish = { throw AppException(LlmError.LLM_UNAVAILABLE, "status=503") }

        service.republishStale()

        assertTrue(output.lineWith("멈춘 작업을 다시 발행하지 못했다").endsWith("cause=LLM_UNAVAILABLE"))
    }

    @Test
    fun `다시 발행하지 못한 작업은 재발행 대기 시간이 지나면 다시 발행한다`() {
        val job = publishedJob()
        clock.advance(settings.republishAfter.plusSeconds(1))
        jobQueue.publishFailure = RuntimeException("큐 장애")
        service.republishStale()
        jobQueue.publishFailure = null
        jobQueue.published.clear()
        clock.advance(settings.republishAfter.plusSeconds(1))

        service.republishStale()

        assertEquals(listOf(job.id), jobQueue.published)
    }

    @Test
    fun `대상이 묶음 크기보다 많으면 다음 주기에 뒤의 작업을 발행한다`() {
        val small = processingJobService(
            jobRepository,
            jobQueue,
            listOf(handler),
            clock,
            settings.copy(republishBatchSize = 2),
        )
        val jobs = List(3) { publishedJob().also { clock.advance(Duration.ofSeconds(1)) } }
        clock.advance(settings.republishAfter)
        jobQueue.published.clear()

        small.republishStale()
        clock.advance(Duration.ofMinutes(5))
        small.republishStale()

        assertEquals(jobs.map { it.id }, jobQueue.published)
    }

    @Test
    fun `멈춘 실행 중 작업을 다시 발행하면 그 메시지로 다시 실행을 잡는다`() {
        val stuck = publishedJob()
        jobQueue.delete(jobQueue.receive(1).single())
        jobRepository.start(stuck.id!!, clock.instant(), clock.instant())
        clock.advance(settings.runningTimeout.plusSeconds(1))

        service.republishStale()
        service.process(jobQueue.receive(1).single())

        assertEquals(JobStatus.DONE, statusOf(stuck))
    }

    @Test
    fun `실행을 잡으면 수행 전에 시작을 알린다`() {
        val job = publishedJob()

        service.process(jobQueue.receive(1).single())

        assertEquals(listOf(job.id), handler.started)
    }

    @Test
    fun `실행을 잡지 못하면 시작을 알리지 않는다`() {
        val job = publishedJob()
        jobQueue.publish(job.id!!)
        val (first, second) = jobQueue.receive(2)
        service.process(first)

        service.process(second)

        assertEquals(listOf(job.id), handler.started)
    }

    @Test
    fun `결과 저장이 이어지는 작업을 만들면 완료 뒤 발행한다`() {
        val job = publishedJob()
        handler.nextJob = { newJob().id }
        jobQueue.published.clear()

        service.process(jobQueue.receive(1).single())

        val next = jobRepository.all().last()
        assertEquals(listOf(next.id), jobQueue.published)
        assertEquals(JobStatus.QUEUED, statusOf(next))
        assertEquals(JobStatus.DONE, statusOf(job))
    }

    @Test
    fun `이어지는 작업 발행이 실패해도 완료는 그대로다`() {
        val job = publishedJob()
        handler.nextJob = { newJob().id }
        jobQueue.publishFailure = IllegalStateException("queue down")

        service.process(jobQueue.receive(1).single())

        assertEquals(JobStatus.DONE, statusOf(job))
        assertEquals(JobStatus.PENDING, statusOf(jobRepository.all().last()))
    }

    @Test
    fun `FAILED 로 끝나면 실패를 알린다`() {
        val job = publishedJob()
        handler.failure = jobFailure("LINK_NOT_FOUND", retryable = false)

        service.process(jobQueue.receive(1).single())

        assertEquals(listOf(job.id!! to "LINK_NOT_FOUND"), handler.failed)
    }

    @Test
    fun `실패 후처리가 이어지는 작업을 만들면 바로 발행한다`() {
        publishedJob()
        handler.failure = jobFailure("LINK_NOT_FOUND", retryable = false)
        handler.nextJobsOnFailed = { listOf(newJob().id!!, newJob().id!!) }
        jobQueue.published.clear()

        service.process(jobQueue.receive(1).single())

        val next = jobRepository.all().takeLast(2)
        assertEquals(next.map { it.id }, jobQueue.published)
        assertTrue(next.all { statusOf(it) == JobStatus.QUEUED })
    }

    @Test
    fun `메시지를 지우지 못해도 실패 후처리와 실패로 끝낸 로그는 남는다`(output: CapturedOutput) {
        val job = publishedJob()
        handler.failure = jobFailure("LINK_BLOCKED", retryable = false)
        jobQueue.deleteFailure = IllegalStateException("큐 장애")

        assertFailsWith<IllegalStateException> { service.process(jobQueue.receive(1).single()) }

        assertEquals(JobStatus.FAILED, statusOf(job))
        assertEquals(listOf(job.id!! to "LINK_BLOCKED"), handler.failed)
        output.lineWith("작업 실패로 끝낸다")
    }

    @Test
    fun `다시 시도할 실패면 실패를 알리지 않는다`() {
        publishedJob()
        handler.failure = jobFailure("LINK_TIMEOUT", retryable = true)

        service.process(jobQueue.receive(1).single())

        assertTrue(handler.failed.isEmpty())
    }

    @Test
    fun `재시도 로그는 WARN 으로 저장물 번호 · 원인 · 상세를 함께 남긴다`(output: CapturedOutput) {
        val job = publishedJob()
        handler.failure = jobFailure(
            "LLM_UNAVAILABLE",
            retryable = true,
            detail = "status=503",
            cause = AppException(LlmError.LLM_UNAVAILABLE, "status=503"),
        )

        service.process(jobQueue.receive(1).single())

        val line = output.lineWith("작업 실패, 다시 시도한다")
        assertTrue(" WARN " in line, line)
        assertTrue(
            line.endsWith(
                "작업 실패, 다시 시도한다: jobId=${job.id}, savedItemId=${job.savedItemId}, attempt=1, " +
                    "code=LLM_UNAVAILABLE, cause=LLM_UNAVAILABLE, detail=status=503",
            ),
            line,
        )
    }

    @Test
    fun `실패로 끝낸 로그는 경보 job-failed 가 찾는 문구와 code 형식을 지킨다`(output: CapturedOutput) {
        val job = publishedJob()
        handler.failure = jobFailure("LINK_UNAVAILABLE", retryable = false, detail = "status=503")

        service.process(jobQueue.receive(1).single())

        // 경보 job-failed(user-features.yaml)가 이 문구를 찾고 code=<코드>, 형식으로 사용자 쪽 코드를 뺀다.
        val line = output.lineWith("작업 실패로 끝낸다")
        assertTrue(" WARN " in line, line)
        assertTrue(
            line.endsWith(
                "작업 실패로 끝낸다: jobId=${job.id}, savedItemId=${job.savedItemId}, attempt=1, " +
                    "code=LINK_UNAVAILABLE, cause=null, detail=status=503",
            ),
            line,
        )
        assertFalse(JOB_FAILED_EXCLUDED.containsMatchIn(line), line)
    }

    @Test
    fun `사용자 쪽에서 끝난 코드의 실패 로그는 경보 job-failed 의 제외 조건에 걸린다`(output: CapturedOutput) {
        publishedJob()
        handler.failure = jobFailure("LINK_NOT_FOUND", retryable = false)

        service.process(jobQueue.receive(1).single())

        val line = output.lineWith("작업 실패로 끝낸다")
        assertTrue(JOB_FAILED_EXCLUDED.containsMatchIn(line), line)
    }

    @Test
    fun `예상하지 못한 예외는 메시지를 뺀 스택을 붙여 ERROR 로 남긴다`(output: CapturedOutput) {
        val job = publishedJob()
        val unexpected = IllegalStateException("https://private.example/secret-path")
        handler.unexpected = unexpected

        service.process(jobQueue.receive(1).single())

        val line = output.lineWith("예상하지 못한 예외로 작업이 실패했다")
        assertTrue(" ERROR " in line, line)
        assertTrue(
            line.endsWith(
                "예상하지 못한 예외로 작업이 실패했다: jobId=${job.id}, savedItemId=${job.savedItemId}, attempt=1, " +
                    "code=${JobServiceError.JOB_UNEXPECTED_ERROR.name}",
            ),
            line,
        )
        assertTrue("java.lang.IllegalStateException" in output.out, output.out)
        assertTrue("at ${unexpected.stackTrace.first()}" in output.out, output.out)
        assertFalse("private.example" in output.out, output.out)
        assertTrue("cause=IllegalStateException" in output.lineWith("작업 실패, 다시 시도한다"))
    }

    @Test
    fun `재시도 기록이 0건이면 다시 시도한다 대신 차례가 지난 실행으로 남긴다`(output: CapturedOutput) {
        val job = publishedJob()
        handler.failure = jobFailure("LINK_TIMEOUT", retryable = true)
        handler.duringHandle = { overtakenByAnotherWorker(job) }

        service.process(jobQueue.receive(1).single())

        assertFalse("다시 시도한다" in output.out, output.out)
        val line = output.lineWith("차례가 지난 실행이라 실패 기록을 버린다")
        assertTrue(" INFO " in line, line)
        assertTrue(line.endsWith("jobId=${job.id}, savedItemId=${job.savedItemId}, attempt=1"), line)
        assertEquals(JobStatus.RUNNING, statusOf(job))
        assertEquals(1, jobQueue.inFlight.size)
    }

    @Test
    fun `실패 기록이 0건이면 작업 실패로 끝낸다 대신 차례가 지난 실행으로 남긴다`(output: CapturedOutput) {
        val job = publishedJob()
        handler.failure = jobFailure("LINK_UNAVAILABLE", retryable = false)
        handler.duringHandle = { overtakenByAnotherWorker(job) }

        service.process(jobQueue.receive(1).single())

        assertFalse("작업 실패로 끝낸다" in output.out, output.out)
        val line = output.lineWith("차례가 지난 실행이라 실패 기록을 버린다")
        assertTrue(" INFO " in line, line)
        assertTrue(line.endsWith("jobId=${job.id}, savedItemId=${job.savedItemId}, attempt=1"), line)
        assertEquals(JobStatus.RUNNING, statusOf(job))
        assertTrue(jobQueue.inFlight.isEmpty())
        assertTrue(handler.failed.isEmpty())
    }

    @Test
    fun `재발행 로그는 INFO 로 건수와 작업 번호 목록을 남긴다`(output: CapturedOutput) {
        newJob()
        newJob()
        clock.advance(settings.republishAfter.plusSeconds(1))

        service.republishStale()

        val line = output.lineWith("멈춘 작업을 다시 발행했다")
        assertTrue(" INFO " in line, line)
        assertTrue(line.endsWith("멈춘 작업을 다시 발행했다: count=2, jobIds=${jobQueue.published}"), line)
    }

    @Test
    fun `재발행 로그의 작업 번호 목록은 100개까지만 남긴다`(output: CapturedOutput) {
        val service = processingJobService(
            jobRepository,
            jobQueue,
            listOf(handler),
            clock,
            settings.copy(republishBatchSize = 101),
        )
        repeat(101) { newJob() }
        clock.advance(settings.republishAfter.plusSeconds(1))

        service.republishStale()

        val line = output.lineWith("멈춘 작업을 다시 발행했다")
        assertTrue(line.endsWith("count=101, jobIds=${jobQueue.published.take(100)}"), line)
    }

    @Test
    fun `결과를 버린 로그는 INFO 로 저장물 번호와 차례 번호를 남긴다`(output: CapturedOutput) {
        val job = publishedJob()
        handler.duringHandle = { overtakenByAnotherWorker(job) }

        service.process(jobQueue.receive(1).single())

        val line = output.lineWith("차례가 지난 실행이라 결과를 버린다")
        assertTrue(" INFO " in line, line)
        assertTrue(line.endsWith("jobId=${job.id}, savedItemId=${job.savedItemId}, attempt=1"), line)
    }

    @Test
    fun `이어지는 작업 발행 실패 로그는 WARN 으로 저장물 번호와 원인 종류를 남긴다`(output: CapturedOutput) {
        val job = publishedJob()
        handler.nextJob = { newJob().id }
        jobQueue.publishFailure = IllegalStateException("https://private.example/secret-path")

        service.process(jobQueue.receive(1).single())

        val next = jobRepository.all().last()
        val line = output.lineWith("이어지는 작업을 발행하지 못했다")
        assertTrue(" WARN " in line, line)
        assertTrue(
            line.endsWith(
                "jobId=${job.id}, savedItemId=${job.savedItemId}, nextJobId=${next.id}, cause=IllegalStateException",
            ),
            line,
        )
        assertFalse("private.example" in output.out, output.out)
    }

    @Test
    fun `실패 후처리 실패 로그는 WARN 으로 저장물 번호와 원인 코드를 남긴다`(output: CapturedOutput) {
        val job = publishedJob()
        handler.failure = jobFailure("LINK_NOT_FOUND", retryable = false)
        handler.onFailedFailure = AppException(LlmError.LLM_UNAVAILABLE, "status=503")

        service.process(jobQueue.receive(1).single())

        val line = output.lineWith("작업 실패 후처리를 하지 못했다")
        assertTrue(" WARN " in line, line)
        assertTrue(line.endsWith("jobId=${job.id}, savedItemId=${job.savedItemId}, cause=LLM_UNAVAILABLE"), line)
    }

    @Test
    fun `실패로 끝낸 로그는 원인이 AppException 이면 에러 코드 이름과 상세를 남긴다`(output: CapturedOutput) {
        val job = publishedJob()
        // 링크 수집기의 AppException detail 을 JobFailure 에 넘긴 실패 모양.
        val cause = AppException(LinkError.LINK_UNAVAILABLE, "status=503")
        handler.failure = jobFailure(cause.errorCode.name, retryable = false, detail = cause.detail, cause = cause)

        service.process(jobQueue.receive(1).single())

        val line = output.lineWith("작업 실패로 끝낸다")
        assertTrue(" WARN " in line, line)
        assertTrue(
            line.endsWith(
                "작업 실패로 끝낸다: jobId=${job.id}, savedItemId=${job.savedItemId}, attempt=1, " +
                    "code=LINK_UNAVAILABLE, cause=LINK_UNAVAILABLE, detail=status=503",
            ),
            line,
        )
        assertTrue(line.indexOf("code=LINK_UNAVAILABLE,") < line.indexOf("detail="), line)
        assertFalse(JOB_FAILED_EXCLUDED.containsMatchIn(line), line)
    }

    @Test
    fun `실패로 끝낸 로그는 원인이 AppException 이 아니면 예외 simpleName 을 남긴다`(output: CapturedOutput) {
        val job = publishedJob()
        handler.unexpected = IllegalStateException("https://private.example/secret-path")

        repeat(settings.maxAttempts) {
            service.process(jobQueue.receive(1).single())
            jobQueue.redeliver()
        }

        val line = output.lineWith("작업 실패로 끝낸다")
        assertTrue(
            line.endsWith(
                "작업 실패로 끝낸다: jobId=${job.id}, savedItemId=${job.savedItemId}, attempt=${settings.maxAttempts}, " +
                    "code=${JobServiceError.JOB_UNEXPECTED_ERROR.name}, cause=IllegalStateException, detail=IllegalStateException",
            ),
            line,
        )
        assertFalse("private.example" in line, line)
    }

    private var nextItemId = 1L

    private fun newJob(savedItemId: Long = nextItemId++): ProcessingJob =
        jobRepository.create(ProcessingJob.create(savedItemId, JobType.ANALYZE, JobReason.INITIAL, clock.instant()))!!

    private fun publishedJob(): ProcessingJob = newJob().also { service.publish(it.id!!) }

    private fun statusOf(job: ProcessingJob): JobStatus = jobRepository.findById(job.id!!)!!.status

    /** 실행이 멈춘 것으로 보일 만큼 시간이 지나 다른 워커가 같은 작업을 다시 잡는다. 이 실행의 차례 번호는 지난 것이 된다. */
    private fun overtakenByAnotherWorker(job: ProcessingJob) {
        clock.advance(settings.runningTimeout.plusSeconds(1))
        jobRepository.start(job.id!!, clock.instant().minus(settings.runningTimeout), clock.instant())
    }

    private fun CapturedOutput.lineWith(text: String): String = out.lines().single { text in it }

    private class StubHandler : JobHandler {
        override val jobType = JobType.ANALYZE
        var failure: JobFailure? = null
        var unexpected: Exception? = null
        var onFailedFailure: RuntimeException? = null
        var duringHandle: () -> Unit = {}
        var calls = 0
        var saved = 0
        var nextJob: (() -> Long?)? = null
        var nextJobsOnFailed: () -> List<Long> = { emptyList() }
        val started = mutableListOf<Long>()
        val failed = mutableListOf<Pair<Long, String>>()

        override fun handle(job: ProcessingJob): JobResult {
            calls++
            duringHandle()
            failure?.let { throw it }
            unexpected?.let { throw it }
            return JobResult {
                saved++
                nextJob?.invoke()
            }
        }

        override fun onStart(job: ProcessingJob) {
            started += job.id!!
        }

        override fun onFailed(job: ProcessingJob, failure: JobFailure): List<Long> {
            onFailedFailure?.let { throw it }
            failed += job.id!! to failure.errorCode
            return nextJobsOnFailed()
        }
    }

    companion object {
        /** 경보 job-failed(`user-features.yaml`)의 제외 조건. 경보를 고치면 여기도 고친다. */
        private val JOB_FAILED_EXCLUDED =
            Regex(
                "code=(ITEM_DELETED|LINK_NOT_FOUND|LINK_BLOCKED|RECLASSIFY_WITHDRAWN|RETRY_WITHDRAWN|MEMO_CLASSIFY_NO_RESULT|LLM_LIMIT_EXCEEDED),",
            )
    }
}
