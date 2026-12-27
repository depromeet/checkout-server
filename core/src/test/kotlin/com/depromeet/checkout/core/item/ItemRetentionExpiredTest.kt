package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.job.FakeProcessingJobRepository
import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.job.ProcessingJob
import org.junit.jupiter.api.Test
import java.time.Instant
import kotlin.test.assertEquals

/** 탈퇴한 회원의 보관 기간이 끝나 저장물을 없앤다. 테이블마다 남은 행이 없는지는 infra 의 `WithdrawnMemberCleanupStorageTest` 가 본다. */
class ItemRetentionExpiredTest {
    private val items = FakeSavedItemRepository()
    private val jobs = FakeProcessingJobRepository { items.findById(it)?.memberId }
    private val service = itemService(items, jobs = jobs)

    @Test
    fun `회원의 저장물을 지운 것까지 처리 작업과 함께 없앤다`() {
        items.put(savedItem(id = 1, memberId = MEMBER_ID))
        items.put(savedItem(id = 2, memberId = MEMBER_ID, deletedAt = NOW))
        listOf(1L, 2L).forEach { createJob(it) }

        service.onMemberRetentionExpired(MEMBER_ID)

        assertEquals(emptyList(), items.all())
        assertEquals(emptyList(), jobs.all())
    }

    @Test
    fun `다른 회원의 저장물과 처리 작업은 그대로 둔다`() {
        items.put(savedItem(id = 1, memberId = MEMBER_ID))
        items.put(savedItem(id = 2, memberId = OTHER_ID))
        listOf(1L, 2L).forEach { createJob(it) }

        service.onMemberRetentionExpired(MEMBER_ID)

        assertEquals(listOf(2L), items.all().map { it.id })
        assertEquals(listOf(2L), jobs.all().map { it.savedItemId })
    }

    @Test
    fun `저장물이 없거나 이미 없앤 회원에 다시 불러도 된다`() {
        items.put(savedItem(id = 1, memberId = MEMBER_ID))

        repeat(2) { service.onMemberRetentionExpired(MEMBER_ID) }

        assertEquals(emptyList(), items.all())
    }

    private fun createJob(itemId: Long) {
        jobs.create(ProcessingJob.create(itemId, JobType.ANALYZE, JobReason.INITIAL, NOW))
    }

    companion object {
        private const val MEMBER_ID = 1L
        private const val OTHER_ID = 2L
        private val NOW = Instant.parse("2026-12-12T03:00:00Z")
    }
}
