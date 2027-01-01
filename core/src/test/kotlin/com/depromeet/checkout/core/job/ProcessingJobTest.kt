package com.depromeet.checkout.core.job

import org.junit.jupiter.api.Test
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ProcessingJobTest {
    @Test
    fun `새 작업은 PENDING 이고 시도 횟수는 0 이다`() {
        val job = ProcessingJob.create(1, JobType.ANALYZE, JobReason.INITIAL, NOW)

        assertEquals(JobStatus.PENDING, job.status)
        assertEquals(0, job.attemptCount)
    }

    @Test
    fun `오류 내용이 500자를 넘으면 만들 수 없다`() {
        assertFailsWith<IllegalArgumentException> {
            ProcessingJob.create(1, JobType.ANALYZE, JobReason.INITIAL, NOW).copy(lastErrorDetail = "가".repeat(501))
        }
    }

    @Test
    fun `끝나지 않은 상태는 대기 · 발행 · 실행 중이다`() {
        val active = setOf(JobStatus.PENDING, JobStatus.QUEUED, JobStatus.RUNNING)

        assertEquals(active, JobStatus.entries.filter { it.isActive }.toSet())
        assertEquals(active, JobStatus.ACTIVE)
    }

    @Test
    fun `정리 사유는 처음 정리 · 다시 정리 · 자동으로 한 번 더 하는 정리이고 자동 분류 사유는 재분류 · 메모 자동 분류다`() {
        assertEquals(
            setOf(JobReason.INITIAL, JobReason.RETRY, JobReason.AUTO_RETRY),
            JobReason.entries.filter { it.isProcessing }.toSet(),
        )
        assertEquals(
            setOf(JobReason.CATEGORY_CHANGED, JobReason.MEMO_CLASSIFY, JobReason.MEMO_WRITTEN),
            JobReason.entries.filter { it.isAutoClassify }.toSet(),
        )
    }

    companion object {
        private val NOW = Instant.parse("2026-11-21T03:00:00Z")
    }
}
