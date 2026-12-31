package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.job.FakeProcessingJobRepository
import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.job.ProcessingJobRepository
import com.depromeet.checkout.core.member.agreedMember
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RetryProgressTest {
    @Test
    fun `다시 정리하는 중인지는 진행 중인 다시 정리 · 최신 정리 작업 · 벡터 작업 · 회원 순서로 읽는다`() {
        // 앞 단계부터 읽어야 읽는 사이 다음 단계로 넘어간 다시 정리를 놓치지 않는다([RetryProgress.requestedAt]).
        val item = savedItem(
            processStatus = ProcessStatus.FAILED,
            failCode = ItemFailReason.TEMPORARY,
            category = Category.PLACE,
        ).copy(id = ITEM_ID)
        val fake = FakeProcessingJobRepository()
        fake.create(ProcessingJob.create(ITEM_ID, JobType.ANALYZE, JobReason.RETRY, NOW))
        val reads = mutableListOf<String>()
        val jobs = ReadRecordingJobRepository(fake, reads)

        val retrying = jobs.isRetryInProgress(
            item,
            ProcessingDeadline(Duration.ofMinutes(5), Duration.ofHours(1)),
            NOW,
        ) {
            reads += "member"
            agreedMember()
        }

        assertTrue(retrying)
        assertEquals(listOf("activeRetry", "latestAnalyze", "activeEmbed", "member"), reads)
    }

    /** 다시 정리 판정의 재료를 읽은 순서를 [reads] 에 남긴다. */
    private class ReadRecordingJobRepository(
        private val delegate: ProcessingJobRepository,
        private val reads: MutableList<String>,
    ) : ProcessingJobRepository by delegate {
        override fun findActiveRetry(savedItemIds: Collection<Long>): List<ProcessingJob> {
            reads += "activeRetry"
            return delegate.findActiveRetry(savedItemIds)
        }

        override fun findLatestAnalyze(savedItemId: Long): ProcessingJob? {
            reads += "latestAnalyze"
            return delegate.findLatestAnalyze(savedItemId)
        }

        override fun existsActiveEmbed(savedItemId: Long): Boolean {
            reads += "activeEmbed"
            return delegate.existsActiveEmbed(savedItemId)
        }
    }

    companion object {
        private const val ITEM_ID = 1L
        private val NOW = Instant.parse("2026-12-12T03:00:00Z")
    }
}
