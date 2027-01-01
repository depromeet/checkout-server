package com.depromeet.checkout.infra.storage.postgresql.job

import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.job.ProcessingJobRepository
import com.depromeet.checkout.infra.storage.postgresql.StorageTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Duration
import java.time.Instant
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 차례를 기다리는 작업(묶음 · 자동으로 한 번 더 정리)의 조회와 상태 전이. 발행 순서 규칙은 core 의 `WaitingJobPublishTest` 가 본다. */
class JpaProcessingJobGroupTest : StorageTest() {
    @Autowired
    private lateinit var jobRepository: ProcessingJobRepository

    private var nextItemId = 1L

    @Test
    fun `첫 작업의 번호로 묶고 이미 진행 중인 정리 작업이 있는 저장물은 뺀다`() {
        val busy = job()
        jobRepository.create(busy)

        val created = jobRepository.createGroup(listOf(busy, job(), job()))

        assertEquals(2, created.size)
        assertEquals(created, created.map { jobRepository.findById(it.id!!) })
        assertEquals(listOf(created[0].id, created[0].id), created.map { it.groupId })
        assertEquals(emptyList(), jobRepository.createGroup(listOf(busy)))
    }

    @Test
    fun `처리하던 묶음을 먼저 주고 벡터 작업까지 끝나야 다음 묶음을 준다`() {
        val first = group(2)
        val second = group(2)
        assertEquals(first, next())
        jobRepository.markQueued(first[0], NOW)
        assertEquals(first.drop(1), next())

        first.forEach { finish(it) }
        val embed = jobRepository.create(jobRepository.findById(first[1])!!.followUp(JobType.EMBED, NOW))!!
        assertEquals(emptyList(), next())
        assertEquals(1, jobRepository.countInFlightAfterWaiting())
        finish(embed.id!!)

        assertEquals(second, next())
        assertEquals(second.take(1), next(limit = 1))
        assertEquals(0, jobRepository.countInFlightAfterWaiting())
    }

    @Test
    fun `번호가 더 큰 묶음을 먼저 처리하던 중이면 그 묶음을 이어서 준다`() {
        group(2)
        val started = group(2)
        start(started[0])

        assertEquals(started.drop(1), next())
    }

    @Test
    fun `자동으로 한 번 더 정리하는 작업은 때가 된 것만 묶음 뒤에 먼저 할 것부터 준다`() {
        val later = create(JobReason.AUTO_RETRY, NOW.plusSeconds(60))
        val sooner = create(JobReason.AUTO_RETRY, NOW.plusSeconds(30))
        val group = group(1)

        assertEquals(group, next())
        assertEquals(group + sooner, next(NOW.plusSeconds(30)))
        assertEquals(group + sooner + later, next(NOW.plusSeconds(60)))
        assertEquals(setOf(2L), jobRepository.findAutoRetried(listOf(2, 3)))
    }

    @Test
    fun `하나씩 요청해 아직 시작하지 않은 작업만 기다리는 작업으로 본다`() {
        group(1)
        create(JobReason.AUTO_RETRY, NOW)
        assertFalse(jobRepository.existsWaitingSingle(NOW))

        val single = create(JobReason.INITIAL, NOW)

        assertTrue(jobRepository.existsWaitingSingle(NOW))
        assertFalse(jobRepository.existsWaitingSingle(NOW.plusSeconds(1)))
        start(single)
        assertFalse(jobRepository.existsWaitingSingle(NOW))
    }

    @Test
    fun `묶음에서 하나가 시작하면 시작하지 않은 나머지에만 그 시각을 남긴다`() {
        val ids = group(3)
        val other = group(1).single()
        val startedAt = NOW.plusSeconds(120)
        start(ids[1], startedAt)
        start(ids[2], startedAt.plusSeconds(60))

        assertEquals(List(3) { startedAt }, ids.map { jobRepository.findById(it)!!.startedAt })
        assertNull(jobRepository.findById(other)!!.startedAt)
    }

    @Test
    fun `같은 묶음의 작업을 동시에 시작해도 교착되지 않고 모두 시작 시각이 남는다`() {
        repeat(10) {
            val ids = group(8)
            val executor = Executors.newFixedThreadPool(4)
            try {
                val attempts = executor.invokeAll(ids.take(4).map { id -> Callable { start(id) } })
                    .map { it.get(20, TimeUnit.SECONDS) }
                assertEquals(List(4) { 1 }, attempts)
            } finally {
                executor.shutdownNow()
            }
            assertTrue(ids.take(4).all { jobRepository.findById(it)!!.startedAt != null })
        }
    }

    @Test
    fun `차례를 기다리는 작업은 발행한 뒤에만 멈춘 작업으로 본다`() {
        val ids = group(2)
        create(JobReason.AUTO_RETRY, NOW)
        jobRepository.markQueued(ids[0], NOW)
        val later = NOW.plus(Duration.ofMinutes(20))

        assertEquals(ids.take(1), jobRepository.findStale(later, later, 100).map { it.id })
    }

    @Test
    fun `저장물마다 가장 최근 정리 작업과 진행 중인 벡터 작업을 한 번에 찾는다`() {
        val first = create(JobReason.INITIAL, NOW)
        finish(first)
        val again = jobRepository.create(ProcessingJob.create(1, JobType.ANALYZE, JobReason.RETRY, NOW))!!
        val other = create(JobReason.INITIAL, NOW)
        jobRepository.create(ProcessingJob.create(2, JobType.EMBED, JobReason.INITIAL, NOW))

        assertEquals(setOf(again.id, other), jobRepository.findLatestAnalyzes(listOf(1, 2, 3)).map { it.id }.toSet())
        assertEquals(setOf(2L), jobRepository.findWithActiveEmbed(listOf(1, 2, 3)))
    }

    private fun group(size: Int): List<Long> = jobRepository.createGroup(List(size) { job() }).map { it.id!! }

    private fun create(reason: JobReason, at: Instant): Long = jobRepository.create(job(reason, at))!!.id!!

    private fun job(reason: JobReason = JobReason.INITIAL, at: Instant = NOW) =
        ProcessingJob.create(nextItemId++, JobType.ANALYZE, reason, at)

    private fun next(now: Instant = NOW, limit: Int = 100): List<Long> =
        jobRepository.findNextWaiting(now, limit).map { it.id!! }

    private fun start(id: Long, now: Instant = NOW): Int? = jobRepository.start(id, now.minusSeconds(300), now)

    private fun finish(id: Long) {
        jobRepository.complete(id, start(id)!!, NOW)
    }
}
