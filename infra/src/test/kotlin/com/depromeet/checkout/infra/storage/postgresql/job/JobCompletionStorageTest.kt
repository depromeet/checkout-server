package com.depromeet.checkout.infra.storage.postgresql.job

import com.depromeet.checkout.core.job.JobCompletionService
import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobResult
import com.depromeet.checkout.core.job.JobStatus
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.job.ProcessingJobRepository
import com.depromeet.checkout.infra.storage.postgresql.StorageTest
import com.depromeet.checkout.infra.storage.postgresql.transactionalProxy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.config.AutowireCapableBeanFactory
import java.time.Clock
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** 작업 완료와 결과 저장이 실제 DB 에서 한 트랜잭션인지. 서비스는 Spring 이 만든 `@Transactional` 프록시로 부른다. */
class JobCompletionStorageTest : StorageTest() {
    @Autowired
    private lateinit var jobRepository: ProcessingJobRepository

    @Autowired
    private lateinit var beanFactory: AutowireCapableBeanFactory

    @Test
    fun `결과 저장이 실패하면 작업 완료도 되돌려 RUNNING 으로 남는다`() {
        val service = beanFactory.transactionalProxy(
            JobCompletionService(jobRepository, Clock.fixed(NOW, ZoneOffset.UTC)),
        )
        val jobId = jobRepository.create(
            ProcessingJob.create(SAVED_ITEM_ID, JobType.ANALYZE, JobReason.INITIAL, NOW),
        )!!.id!!
        jobRepository.markQueued(jobId, NOW)
        val attempt = jobRepository.start(jobId, NOW, NOW)!!

        assertFailsWith<IllegalStateException> {
            service.complete(jobId, attempt, JobResult { error("결과 저장 실패(테스트)") })
        }

        val job = jobRepository.findById(jobId)!!
        assertEquals(JobStatus.RUNNING, job.status)
        assertNull(job.completedAt)
    }

    companion object {
        private const val SAVED_ITEM_ID = 100L
    }
}
