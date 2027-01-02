package com.depromeet.checkout.core.job

import com.depromeet.checkout.core.common.FixedClock
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** 차례를 기다리는 작업(묶음 · 자동으로 한 번 더 정리)을 조금씩 발행하는 예약 작업. */
class WaitingJobPublishTest {
    private val clock = FixedClock(Instant.parse("2027-01-01T03:00:00Z"))
    private val jobs = FakeProcessingJobRepository()
    private val queue = FakeJobQueue()
    private val settings = TEST_PROCESSING_JOB_SETTINGS.copy(waitingInFlight = 3)
    private val service =
        ProcessingJobService(jobs, queue, emptyList(), JobCompletionService(jobs, clock), settings, clock)
    private var nextItemId = 1L

    @Test
    fun `먼저 만든 묶음부터 만든 순서대로 정한 수만큼만 발행한다`() {
        val first = group(5)
        group(5)

        assertEquals(3, service.publishWaiting())

        assertEquals(first.take(3), queue.published)
        assertEquals(0, service.publishWaiting())
    }

    @Test
    fun `끝난 만큼 이어서 발행하고 벡터 작업까지 끝나야 다음 묶음으로 넘어간다`() {
        val first = group(2)
        val second = group(2)
        service.publishWaiting()
        finish(first[0])
        val attempt = start(first[1])
        jobs.complete(first[1], attempt, clock.instant())
        val embed = jobs.create(jobs.findById(first[1])!!.followUp(JobType.EMBED, clock.instant()))!!
        service.publish(embed.id!!)

        assertEquals(0, service.publishWaiting())
        finish(embed.id)
        service.publishWaiting()

        assertEquals(second, queue.published.takeLast(2))
    }

    @Test
    fun `하나씩 요청한 작업이 기다리고 있으면 이번에는 발행하지 않는다`() {
        val waiting = group(2)
        val single = jobs.create(job())!!
        service.publish(single.id!!)

        assertEquals(0, service.publishWaiting())
        start(single.id)

        assertEquals(2, service.publishWaiting())
        assertEquals(waiting, queue.published.drop(1))
    }

    @Test
    fun `하나씩 요청한 작업이 1분 넘게 기다리고 있으면 더 기다리지 않고 발행한다`() {
        group(2)
        jobs.create(job())
        clock.advance(Duration.ofMinutes(1).plusSeconds(1))

        assertEquals(2, service.publishWaiting())
    }

    @Test
    fun `자동으로 한 번 더 정리하는 작업은 정한 때가 되어야 발행하고 묶음이 자리를 다 쓰면 기다린다`() {
        val dueAt = clock.instant().plus(Duration.ofMinutes(30))
        val retry = jobs.create(job(JobReason.AUTO_RETRY, dueAt))!!

        assertEquals(0, service.publishWaiting())
        clock.advance(Duration.ofMinutes(30))
        val group = group(3)
        service.publishWaiting()

        assertEquals(group, queue.published)
        finish(group[0])
        service.publishWaiting()
        assertEquals(group + retry.id!!, queue.published)
    }

    @Test
    fun `묶음에서 하나가 시작하면 아직 시작하지 않은 나머지도 그때부터 센다`() {
        val ids = group(3)
        val other = group(1).single()
        val startedAt = clock.advance(Duration.ofMinutes(2)).let { clock.instant() }
        start(ids[1])
        clock.advance(Duration.ofMinutes(1))
        start(ids[2])

        assertEquals(List(3) { startedAt }, ids.map { jobs.findById(it)!!.startedAt })
        assertNull(jobs.findById(other)!!.startedAt)
    }

    @Test
    fun `차례를 기다리는 작업은 오래 기다려도 멈춘 작업으로 보고 다시 발행하지 않는다`() {
        group(5)
        jobs.create(job(JobReason.AUTO_RETRY, clock.instant()))
        service.publishWaiting()
        val published = queue.published.toList()
        clock.advance(settings.republishAfter.plusSeconds(1))

        service.republishStale()

        // 큐에 넣었는데 시작하지 못한 것만 다시 발행한다.
        assertEquals(published + published, queue.published)
    }

    @Test
    fun `이미 진행 중인 정리 작업이 있는 저장물은 묶음에서 빠진다`() {
        val busy = job()
        jobs.create(busy)

        val created = jobs.createGroup(listOf(busy, job(), job()))

        assertEquals(2, created.size)
        assertEquals(created.map { created.first().id }, created.map { it.groupId })
        assertEquals(emptyList(), jobs.createGroup(listOf(busy)))
    }

    @Test
    fun `발행에 실패하면 나머지는 이번에 시도하지 않고 다음 주기에 같은 작업부터 다시 발행한다`() {
        val waiting = group(3)
        val tried = mutableListOf<Long>()
        val failing = object : JobQueue by queue {
            override fun publish(jobId: Long) {
                tried += jobId
                if (jobId == waiting[1]) throw JobQueueException("작업 큐 발행 실패", IllegalStateException())
                queue.publish(jobId)
            }
        }
        val blocked =
            ProcessingJobService(jobs, failing, emptyList(), JobCompletionService(jobs, clock), settings, clock)

        assertEquals(1, blocked.publishWaiting())

        assertEquals(waiting.take(2), tried)
        assertEquals(
            listOf(JobStatus.QUEUED, JobStatus.PENDING, JobStatus.PENDING),
            waiting.map { jobs.findById(it)!!.status },
        )
        assertEquals(2, service.publishWaiting())
        assertEquals(waiting, queue.published)
    }

    private fun group(size: Int): List<Long> = jobs.createGroup(List(size) { job() }).map { it.id!! }

    private fun job(reason: JobReason = JobReason.INITIAL, at: Instant = clock.instant()) =
        ProcessingJob.create(nextItemId++, JobType.ANALYZE, reason, at)

    private fun start(id: Long): Int = jobs.start(id, clock.instant().minus(settings.runningTimeout), clock.instant())!!

    private fun finish(id: Long) {
        jobs.complete(id, start(id), clock.instant())
    }
}
