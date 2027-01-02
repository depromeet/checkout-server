package com.depromeet.checkout.infra.storage.postgresql.job

import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobStatus
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.job.ProcessingJobRepository
import com.depromeet.checkout.infra.storage.postgresql.StorageTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class JpaProcessingJobRepositoryTest : StorageTest() {
    @Autowired
    private lateinit var jobRepository: ProcessingJobRepository

    /** 다음 릴리스가 만든 작업이다. 운영을 이 앱으로 되돌려도 상세 · 재발행이 읽을 수 있어야 한다. */
    @ParameterizedTest
    @ValueSource(strings = ["MEMO_WRITTEN"])
    fun `다음 릴리스가 만든 사유의 작업을 읽는다`(reason: String) {
        val savedItemId = 987_654L
        jdbcTemplate.update(
            """
            insert into processing_job
                (saved_item_id, job_type, reason, status, attempt_count, status_changed_at, created_at)
            values (?, 'ANALYZE', ?, 'PENDING', 0, ?, ?)
            """,
            savedItemId,
            reason,
            Timestamp.from(NOW),
            Timestamp.from(NOW),
        )

        val latest = jobRepository.findLatestAnalyze(savedItemId)
        val stale = jobRepository.findStale(NOW.plusSeconds(1), NOW.plusSeconds(1), 10)

        assertEquals(reason, latest?.reason?.name)
        assertEquals(listOf(latest?.id), stale.filter { it.savedItemId == savedItemId }.map { it.id })
    }

    @Test
    fun `진행 중인 ANALYZE 작업이 없으면 PENDING 으로 만든다`() {
        val job = jobRepository.create(analyze())

        assertEquals(JobStatus.PENDING, assertNotNull(job).status)
    }

    @Test
    fun `진행 중인 ANALYZE 작업이 있으면 새로 만들지 않는다`() {
        jobRepository.create(analyze())

        val second = jobRepository.create(analyze(JobReason.RETRY))

        assertNull(second)
    }

    @Test
    fun `동시에 ANALYZE 작업을 만들어도 하나만 만들어진다`() {
        val ready = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(4)

        val results = (1..4).map {
            executor.submit(
                Callable {
                    ready.await()
                    jobRepository.create(analyze(JobReason.RETRY))
                },
            )
        }
        ready.countDown()
        val created = results.mapNotNull { it.get() }
        executor.shutdown()

        assertEquals(1, created.size)
    }

    @Test
    fun `이전 ANALYZE 작업이 끝났으면 새로 만든다`() {
        val first = jobRepository.create(analyze())!!
        jobRepository.failUnfinished(first.id!!, "TIMEOUT", null, NOW)

        val second = jobRepository.create(analyze(JobReason.RETRY))

        assertNotNull(second)
    }

    @Test
    fun `진행 중인 ANALYZE 작업이 있어도 EMBED 작업은 만든다`() {
        jobRepository.create(analyze())

        val embed = jobRepository.create(ProcessingJob.create(SAVED_ITEM_ID, JobType.EMBED, JobReason.INITIAL, NOW))

        assertNotNull(embed)
    }

    @Test
    fun `대기 중인 EMBED 작업이 있으면 하나 더 만들어도 예외 없이 하나만 남는다`() {
        val first = jobRepository.create(embed())!!
        jobRepository.markQueued(first.id!!, NOW)

        val second = jobRepository.create(embed())

        assertNull(second)
        assertEquals(1, countEmbedJobs())
    }

    @Test
    fun `실행 중인 EMBED 작업만 있으면 새 EMBED 작업을 만든다`() {
        val running = jobRepository.create(embed())!!.id!!
        jobRepository.start(running, NOW, NOW)

        val next = jobRepository.create(embed())

        assertEquals(JobStatus.PENDING, assertNotNull(next).status)
        assertEquals(2, countEmbedJobs())
    }

    @Test
    fun `다른 저장물의 대기 중인 EMBED 작업은 막지 않는다`() {
        jobRepository.create(embed())

        val other = jobRepository.create(embed(savedItemId = SAVED_ITEM_ID + 1))

        assertNotNull(other)
    }

    @Test
    fun `PENDING 작업만 QUEUED 로 바꾼다`() {
        val id = jobRepository.create(analyze())!!.id!!

        val first = jobRepository.markQueued(id, NOW)
        val second = jobRepository.markQueued(id, NOW)

        assertEquals(1, first)
        assertEquals(0, second)
        assertEquals(JobStatus.QUEUED, jobRepository.findById(id)?.status)
    }

    @Test
    fun `QUEUED 작업을 시작하면 RUNNING 이 되고 차례 번호 1 을 돌려준다`() {
        val id = queuedJob()

        val attempt = jobRepository.start(id, NOW.minus(VISIBILITY), NOW)

        assertEquals(1, attempt)
        val job = assertNotNull(jobRepository.findById(id))
        assertEquals(JobStatus.RUNNING, job.status)
        assertEquals(1, job.attemptCount)
    }

    @Test
    fun `가시성 제한 시간이 지나지 않은 RUNNING 작업은 다시 시작하지 않는다`() {
        val id = queuedJob()
        jobRepository.start(id, NOW.minus(VISIBILITY), NOW)

        val attempt = jobRepository.start(id, NOW.minus(VISIBILITY), NOW.plusSeconds(10))

        assertNull(attempt)
    }

    @Test
    fun `가시성 제한 시간이 지난 RUNNING 작업은 다시 시작하고 차례 번호가 오른다`() {
        val id = queuedJob()
        jobRepository.start(id, NOW.minus(VISIBILITY), NOW)
        val later = NOW.plus(VISIBILITY).plusSeconds(1)

        val attempt = jobRepository.start(id, later.minus(VISIBILITY), later)

        assertEquals(2, attempt)
    }

    @Test
    fun `끝난 작업은 다시 시작하지 않는다`() {
        val id = queuedJob()
        val attempt = jobRepository.start(id, NOW.minus(VISIBILITY), NOW)!!
        jobRepository.complete(id, attempt, NOW)

        val again = jobRepository.start(id, NOW.plus(VISIBILITY), NOW.plus(VISIBILITY))

        assertNull(again)
    }

    @Test
    fun `내 차례 번호가 맞으면 DONE 으로 끝낸다`() {
        val id = queuedJob()
        val attempt = jobRepository.start(id, NOW.minus(VISIBILITY), NOW)!!

        val updated = jobRepository.complete(id, attempt, NOW)

        assertEquals(1, updated)
        val job = assertNotNull(jobRepository.findById(id))
        assertEquals(JobStatus.DONE, job.status)
        assertEquals(NOW, job.completedAt)
    }

    @Test
    fun `다른 워커가 다시 가져간 작업은 늦게 끝낸 워커가 바꾸지 못한다`() {
        val id = queuedJob()
        val myAttempt = jobRepository.start(id, NOW.minus(VISIBILITY), NOW)!!
        val later = NOW.plus(VISIBILITY).plusSeconds(1)
        jobRepository.start(id, later.minus(VISIBILITY), later)

        val completed = jobRepository.complete(id, myAttempt, later)
        val requeued = jobRepository.requeue(id, myAttempt, "TIMEOUT", null, later)
        val failed = jobRepository.fail(id, myAttempt, "NOT_FOUND", null, later)

        assertEquals(listOf(0, 0, 0), listOf(completed, requeued, failed))
        assertEquals(JobStatus.RUNNING, jobRepository.findById(id)?.status)
    }

    @Test
    fun `재시도할 수 있는 실패는 QUEUED 로 돌리고 오류를 남긴다`() {
        val id = queuedJob()
        val attempt = jobRepository.start(id, NOW.minus(VISIBILITY), NOW)!!

        val updated = jobRepository.requeue(id, attempt, "TIMEOUT", "수집 시간 초과", NOW)

        assertEquals(1, updated)
        val job = assertNotNull(jobRepository.findById(id))
        assertEquals(JobStatus.QUEUED, job.status)
        assertEquals("TIMEOUT", job.lastErrorCode)
        assertEquals("수집 시간 초과", job.lastErrorDetail)
    }

    @Test
    fun `재시도할 수 없는 실패는 FAILED 로 끝낸다`() {
        val id = queuedJob()
        val attempt = jobRepository.start(id, NOW.minus(VISIBILITY), NOW)!!

        val updated = jobRepository.fail(id, attempt, "NOT_FOUND", null, NOW)

        assertEquals(1, updated)
        val job = assertNotNull(jobRepository.findById(id))
        assertEquals(JobStatus.FAILED, job.status)
        assertEquals(NOW, job.completedAt)
    }

    @Test
    fun `DLQ 처리는 끝나지 않은 작업만 FAILED 로 바꾼다`() {
        val unfinished = queuedJob()
        val done = jobRepository.create(
            ProcessingJob.create(SAVED_ITEM_ID, JobType.EMBED, JobReason.INITIAL, NOW),
        )!!.id!!
        jobRepository.complete(done, jobRepository.start(done, NOW, NOW)!!, NOW)

        val first = jobRepository.failUnfinished(unfinished, "DLQ", null, NOW)
        val second = jobRepository.failUnfinished(done, "DLQ", null, NOW)

        assertEquals(1, first)
        assertEquals(0, second)
        assertEquals(JobStatus.DONE, jobRepository.findById(done)?.status)
    }

    @Test
    fun `오래 멈춘 작업만 재발행 대상으로 찾는다`() {
        val stalePending = jobRepository.create(analyze(savedItemId = 1))!!.id!!
        val staleRunning = queuedJob(savedItemId = 2)
        jobRepository.start(staleRunning, NOW.minus(VISIBILITY), NOW)
        jobRepository.create(analyze(savedItemId = 3, now = NOW.plusSeconds(600)))
        val finished = queuedJob(savedItemId = 4)
        jobRepository.failUnfinished(finished, "DLQ", null, NOW)
        val checkAt = NOW.plusSeconds(600)

        val stale = jobRepository.findStale(
            queuedBefore = checkAt.minusSeconds(300),
            runningBefore = checkAt.minus(VISIBILITY),
            limit = 10,
        )

        assertEquals(setOf(stalePending, staleRunning), stale.map { it.id }.toSet())
    }

    @Test
    fun `재발행으로 시각을 올린 작업은 다음 주기의 대상에서 빠져 뒤의 작업이 묶음에 들어온다`() {
        val jobs = (1L..3L).map { savedItemId ->
            val createdAt = NOW.plusSeconds(savedItemId)
            jobRepository.create(analyze(savedItemId = savedItemId, now = createdAt))!!.id!!
                .also { jobRepository.markQueued(it, createdAt) }
        }
        val firstAt = NOW.plus(REPUBLISH_AFTER).plusSeconds(10)
        val secondAt = firstAt.plus(Duration.ofMinutes(5))

        val first = jobRepository.findStale(firstAt.minus(REPUBLISH_AFTER), firstAt.minus(VISIBILITY), limit = 2)
        first.forEach { jobRepository.markRepublished(it.id!!, firstAt.minus(REPUBLISH_AFTER), firstAt) }
        val second = jobRepository.findStale(secondAt.minus(REPUBLISH_AFTER), secondAt.minus(VISIBILITY), limit = 2)

        assertEquals(jobs.take(2), first.map { it.id })
        assertEquals(listOf(jobs[2]), second.map { it.id })
    }

    @Test
    fun `여러 스케줄러가 동시에 같은 작업의 재발행을 맡으려 하면 하나만 맡는다`() {
        val jobs = (1L..20L).map { jobRepository.create(analyze(savedItemId = it))!!.id!! }
        val now = NOW.plus(REPUBLISH_AFTER).plusSeconds(1)
        val queuedBefore = now.minus(REPUBLISH_AFTER)
        val ready = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(4)

        val results = (1..4).map {
            executor.submit(
                Callable {
                    ready.await()
                    jobs.filter { jobRepository.markRepublished(it, queuedBefore, now) == 1 }
                },
            )
        }
        ready.countDown()
        val claimed = results.flatMap { it.get() }
        executor.shutdown()

        assertEquals(jobs.sorted(), claimed.sorted())
        jobs.forEach { assertEquals(JobStatus.QUEUED, jobRepository.findById(it)?.status) }
    }

    @Test
    fun `저장물마다 가장 최근에 만든 정리 작업의 시각을 준다`() {
        val first = jobRepository.create(analyze(now = NOW))!!.id!!
        jobRepository.failUnfinished(first, "TEST", null, NOW)
        jobRepository.create(analyze(JobReason.RETRY, now = NOW.plusSeconds(60)))
        jobRepository.create(
            ProcessingJob.create(SAVED_ITEM_ID, JobType.EMBED, JobReason.MEMO_CHANGED, NOW.plusSeconds(120)),
        )
        jobRepository.create(analyze(savedItemId = SAVED_ITEM_ID + 1, now = NOW.plusSeconds(30)))
        jobRepository.create(analyze(savedItemId = SAVED_ITEM_ID + 2, now = NOW.plusSeconds(90)))

        val latest = jobRepository.findLatestAnalyzeCreatedAt(
            listOf(SAVED_ITEM_ID, SAVED_ITEM_ID + 1, SAVED_ITEM_ID + 3),
        )

        assertEquals(mapOf(SAVED_ITEM_ID to NOW.plusSeconds(60), SAVED_ITEM_ID + 1 to NOW.plusSeconds(30)), latest)
    }

    @Test
    fun `정리 작업 시각에 메모 자동 분류 작업은 세지 않는다`() {
        val itemId = SAVED_ITEM_ID + 20
        val first = jobRepository.create(analyze(savedItemId = itemId, now = NOW))!!.id!!
        jobRepository.failUnfinished(first, "TEST", null, NOW)
        listOf(JobReason.MEMO_CLASSIFY, JobReason.MEMO_WRITTEN).forEach { reason ->
            val id = jobRepository.create(analyze(reason, savedItemId = itemId, now = NOW.plusSeconds(60)))!!.id!!
            jobRepository.failUnfinished(id, "TEST", null, NOW.plusSeconds(60))
        }

        val latest = jobRepository.findLatestAnalyzeCreatedAt(listOf(itemId))

        assertEquals(mapOf(itemId to NOW), latest)
    }

    @Test
    fun `다시 동의해 벡터 작업만 다시 넣었으면 정리 작업 시각은 그 벡터 작업을 만든 시각이다`() {
        val itemId = SAVED_ITEM_ID + 22
        listOf(JobType.ANALYZE to NOW, JobType.EMBED to NOW.plusSeconds(10)).forEach { (type, at) ->
            val job = jobRepository.create(ProcessingJob.create(itemId, type, JobReason.INITIAL, at))!!
            jobRepository.complete(job.id!!, jobRepository.start(job.id!!, at, at)!!, at)
        }
        val beforeResume = jobRepository.findLatestAnalyzeCreatedAt(listOf(itemId))
        jobRepository.create(ProcessingJob.create(itemId, JobType.EMBED, JobReason.INITIAL, NOW.plusSeconds(60)))

        val resumed = jobRepository.findLatestAnalyzeCreatedAt(listOf(itemId))

        assertEquals(mapOf(itemId to NOW), beforeResume)
        assertEquals(mapOf(itemId to NOW.plusSeconds(60)), resumed)
    }

    @Test
    fun `자동으로 한 번 더 하는 정리의 벡터 작업만 다시 넣었어도 정리 작업 시각은 그 벡터 작업을 만든 시각이다`() {
        val itemId = SAVED_ITEM_ID + 23
        listOf(
            Triple(JobType.ANALYZE, JobReason.INITIAL, NOW),
            Triple(JobType.ANALYZE, JobReason.AUTO_RETRY, NOW.plusSeconds(5)),
            Triple(JobType.EMBED, JobReason.AUTO_RETRY, NOW.plusSeconds(10)),
        ).forEach { (type, reason, at) ->
            val job = jobRepository.create(ProcessingJob.create(itemId, type, reason, at))!!
            jobRepository.complete(job.id!!, jobRepository.start(job.id!!, at, at)!!, at)
        }
        val beforeResume = jobRepository.findLatestAnalyzeCreatedAt(listOf(itemId))
        jobRepository.create(ProcessingJob.create(itemId, JobType.EMBED, JobReason.AUTO_RETRY, NOW.plusSeconds(60)))

        val resumed = jobRepository.findLatestAnalyzeCreatedAt(listOf(itemId))

        assertEquals(mapOf(itemId to NOW), beforeResume)
        assertEquals(mapOf(itemId to NOW.plusSeconds(60)), resumed)
    }

    @Test
    fun `가장 최근 정리 작업은 생성 시각이 앞서도 나중에 만든 작업이다`() {
        val itemId = SAVED_ITEM_ID + 21
        val first = jobRepository.create(analyze(JobReason.MEMO_CLASSIFY, savedItemId = itemId, now = NOW))!!.id!!
        jobRepository.failUnfinished(first, "TEST", null, NOW)
        val second = jobRepository.create(
            analyze(JobReason.MEMO_CLASSIFY, savedItemId = itemId, now = NOW.minusSeconds(1)),
        )!!.id!!

        assertEquals(second, jobRepository.findLatestAnalyze(itemId)!!.id)
    }

    @Test
    fun `저장물을 하나도 주지 않으면 정리 작업 시각도 없다`() {
        assertEquals(emptyMap(), jobRepository.findLatestAnalyzeCreatedAt(emptyList()))
    }

    @Test
    fun `진행 중인 정리 작업은 사유와 상관없이 대기 · 실행 중인 정리 작업만 본다`() {
        val running = SAVED_ITEM_ID + 10
        val reclassifying = SAVED_ITEM_ID + 11
        val finishedOrEmbed = SAVED_ITEM_ID + 12
        jobRepository.start(jobRepository.create(analyze(savedItemId = running))!!.id!!, NOW, NOW)
        jobRepository.markQueued(
            jobRepository.create(analyze(JobReason.CATEGORY_CHANGED, savedItemId = reclassifying))!!.id!!,
            NOW,
        )
        jobRepository.failUnfinished(
            jobRepository.create(analyze(savedItemId = finishedOrEmbed))!!.id!!,
            "TEST",
            null,
            NOW,
        )
        jobRepository.create(embed(savedItemId = finishedOrEmbed))

        assertTrue(jobRepository.existsActiveAnalyze(running))
        assertTrue(jobRepository.existsActiveAnalyze(reclassifying))
        assertFalse(jobRepository.existsActiveAnalyze(finishedOrEmbed))
    }

    private fun analyze(reason: JobReason = JobReason.INITIAL, savedItemId: Long = SAVED_ITEM_ID, now: Instant = NOW) =
        ProcessingJob.create(savedItemId, JobType.ANALYZE, reason, now)

    private fun embed(savedItemId: Long = SAVED_ITEM_ID) =
        ProcessingJob.create(savedItemId, JobType.EMBED, JobReason.INITIAL, NOW)

    private fun countEmbedJobs(): Int = jdbcTemplate.queryForObject(
        "select count(*) from processing_job where saved_item_id = ? and job_type = 'EMBED'",
        Int::class.java,
        SAVED_ITEM_ID,
    )!!

    private fun queuedJob(savedItemId: Long = SAVED_ITEM_ID): Long {
        val id = jobRepository.create(analyze(savedItemId = savedItemId))!!.id!!
        jobRepository.markQueued(id, NOW)
        return id
    }

    companion object {
        private const val SAVED_ITEM_ID = 100L
        private val VISIBILITY: Duration = Duration.ofMinutes(5)
        private val REPUBLISH_AFTER: Duration = Duration.ofMinutes(10)
    }
}
