package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.item.processing.pauseForAiTransferWithdrawal
import com.depromeet.checkout.core.job.FakeProcessingJobRepository
import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.member.FakeMemberRepository
import com.depromeet.checkout.core.member.MemberConsentService
import com.depromeet.checkout.core.member.agreedMember
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 정리 상태 카드의 `requestedAt`(spec `be/api-import.md` 2절). 저장 · 다시 정리 · 재분류를 요청한 시각과
 * 멈춘 정리가 다시 이어진 시각 중 가장 최근이다. 넷 모두 정리(ANALYZE) 작업을 만들므로 가장 최근 정리 작업을 만든 시각이다.
 * 벡터 단계에서 멈췄다가 벡터 작업만 다시 넣었으면 그 벡터 작업을 만든 시각이다.
 * 정리 실패 저장물의 메모 자동 분류 작업은 세지 않는다.
 */
class ItemImportRequestedAtTest {
    private val clock = FixedClock(SAVED_AT)
    private val items = FakeSavedItemRepository()
    private val members = FakeMemberRepository()
    private val jobs = FakeProcessingJobRepository { items.findById(it)?.memberId }
    private val service = itemService(items, members, jobs, clock = clock)
    private val memberId = members.save(agreedMember()).id!!

    @Test
    fun `저장만 한 저장물은 저장한 시각이다`() {
        val itemId = service.save(memberId, "https://example.com/a", null).card.itemId

        assertEquals(SAVED_AT, cardOf(itemId).requestedAt)
    }

    @Test
    fun `정리 작업이 없는 저장물은 저장한 시각이다`() {
        val itemId = items.put(
            savedItem(memberId = memberId, processStatus = ProcessStatus.PENDING, createdAt = SAVED_AT),
        ).id!!

        assertEquals(SAVED_AT, cardOf(itemId).requestedAt)
    }

    @Test
    fun `다시 동의해 멈춘 정리가 이어지면 이어진 시각이다`() {
        val itemId = items.put(
            savedItem(memberId = memberId, processStatus = ProcessStatus.PENDING, createdAt = SAVED_AT),
        ).id!!
        jobs.create(ProcessingJob.create(itemId, JobType.ANALYZE, JobReason.INITIAL, SAVED_AT))
            .also { jobs.failUnfinished(it!!.id!!, "TEST", null, SAVED_AT) }
        clock.advance(Duration.ofHours(1))

        service.resumePendingItems(memberId)

        assertEquals(SAVED_AT.plus(Duration.ofHours(1)), cardOf(itemId).requestedAt)
    }

    @Test
    fun `철회로 건너뛴 벡터 작업만 다시 넣어 정리가 이어지면 이어진 시각이다`() {
        val itemId = processingItem()
        complete(JobType.ANALYZE, itemId, JobReason.INITIAL)
        val skipped = complete(JobType.EMBED, itemId, JobReason.INITIAL)
        clock.advance(Duration.ofMinutes(20))

        pauseForAiTransferWithdrawal(skipped, items, jobs, MemberConsentService(members), clock.instant())

        assertEquals(JobType.EMBED, jobs.findActive(itemId).single().jobType)
        assertEquals(SAVED_AT.plus(Duration.ofMinutes(20)), cardOf(itemId).requestedAt)
    }

    @Test
    fun `자동으로 한 번 더 하는 정리의 벡터 작업만 다시 넣어도 이어진 시각이고 메모를 써서 시작한 분류는 세지 않는다`() {
        val itemId = processingItem()
        complete(JobType.ANALYZE, itemId, JobReason.AUTO_RETRY)
        complete(JobType.EMBED, itemId, JobReason.AUTO_RETRY)
        val resumedAt = SAVED_AT.plus(Duration.ofMinutes(20))
        jobs.create(ProcessingJob.create(itemId, JobType.EMBED, JobReason.AUTO_RETRY, resumedAt))
        val memoWrittenAt = resumedAt.plus(Duration.ofMinutes(1))
        jobs.create(ProcessingJob.create(itemId, JobType.ANALYZE, JobReason.MEMO_WRITTEN, memoWrittenAt))

        assertEquals(resumedAt, cardOf(itemId).requestedAt)
    }

    @Test
    fun `정리 작업에 이어진 벡터 작업은 요청 시각을 바꾸지 않는다`() {
        val itemId = processingItem()
        complete(JobType.ANALYZE, itemId, JobReason.INITIAL)
        clock.advance(Duration.ofMinutes(1))

        jobs.create(ProcessingJob.create(itemId, JobType.EMBED, JobReason.INITIAL, clock.instant()))

        assertEquals(SAVED_AT, cardOf(itemId).requestedAt)
    }

    @Test
    fun `메모 변경 · 재분류의 벡터 작업은 앞선 벡터 작업이 있어도 요청 시각을 바꾸지 않는다`() {
        listOf(JobReason.MEMO_CHANGED, JobReason.CATEGORY_CHANGED).forEach { reason ->
            val itemId = processingItem()
            complete(JobType.ANALYZE, itemId, JobReason.INITIAL)
            complete(JobType.EMBED, itemId, JobReason.INITIAL)

            jobs.create(ProcessingJob.create(itemId, JobType.EMBED, reason, SAVED_AT.plus(Duration.ofMinutes(1))))

            assertEquals(SAVED_AT, cardOf(itemId).requestedAt, "$reason")
        }
    }

    @Test
    fun `다시 정리를 요청하면 요청한 시각이다`() {
        val itemId = items.put(
            savedItem(memberId = memberId, processStatus = ProcessStatus.FAILED, category = null, createdAt = SAVED_AT),
        ).id!!
        clock.advance(Duration.ofMinutes(30))

        service.enqueueAnalyze(itemId, JobReason.RETRY)

        assertEquals(SAVED_AT.plus(Duration.ofMinutes(30)), cardOf(itemId).requestedAt)
    }

    @Test
    fun `재분류가 끝나 미분류로 남아도 마지막 재분류를 요청한 시각이다`() {
        val itemId = items.put(
            savedItem(
                memberId = memberId,
                category = null,
                memo = "메모",
                memoWrittenAt = SAVED_AT,
                createdAt = SAVED_AT,
            ),
        ).id!!
        clock.advance(Duration.ofMinutes(10))
        reclassifying(itemId)
        jobs.failUnfinished(jobs.findLatestAnalyze(itemId)!!.id!!, "TEST", null, clock.instant())

        val card = cardOf(itemId)

        assertFalse(card.reclassifying)
        assertEquals(SAVED_AT.plus(Duration.ofMinutes(10)), card.requestedAt)
    }

    @Test
    fun `메모를 바꿔 만든 임베딩 작업은 정리 요청으로 세지 않는다`() {
        val itemId = items.put(
            savedItem(
                memberId = memberId,
                category = null,
                memo = "메모",
                memoWrittenAt = SAVED_AT,
                createdAt = SAVED_AT,
            ),
        ).id!!
        clock.advance(Duration.ofMinutes(5))

        service.writeMemo(memberId, itemId, "새 메모")

        assertEquals(SAVED_AT, cardOf(itemId).requestedAt)
    }

    @Test
    fun `정리 실패 저장물의 메모 자동 분류는 정리 요청으로 세지 않는다`() {
        val itemId = items.put(
            savedItem(memberId = memberId, processStatus = ProcessStatus.FAILED, category = null, createdAt = SAVED_AT),
        ).id!!
        clock.advance(Duration.ofMinutes(5))

        service.writeMemo(memberId, itemId, "새 메모")

        assertEquals(SAVED_AT, cardOf(itemId).requestedAt)
    }

    @Test
    fun `정리 상태 확인도 같은 기준이다`() {
        val itemId = items.put(
            savedItem(
                memberId = memberId,
                category = null,
                memo = "메모",
                memoWrittenAt = SAVED_AT,
                createdAt = SAVED_AT,
            ),
        ).id!!
        clock.advance(Duration.ofMinutes(10))
        reclassifying(itemId)

        val card = service.importStatus(memberId, listOf(itemId)).items.single()

        assertEquals(SAVED_AT.plus(Duration.ofMinutes(10)), card.requestedAt)
    }

    @Test
    fun `이미 저장한 링크를 다시 보내면 기존 저장물의 재분류 중과 요청 시각을 준다`() {
        val itemId = service.save(memberId, "https://example.com/a", null).card.itemId
        jobs.all().forEach { jobs.failUnfinished(it.id!!, "TEST", null, SAVED_AT) }
        items.updateProcessStatus(itemId, ProcessStatus.DONE, null, SAVED_AT)
        clock.advance(Duration.ofMinutes(10))
        reclassifying(itemId)

        val card = service.save(memberId, "https://example.com/a", null).card

        assertTrue(card.reclassifying)
        assertEquals(SAVED_AT.plus(Duration.ofMinutes(10)), card.requestedAt)
    }

    /** 앞 릴리스가 넣은 재분류 작업. 이제 만들지 않지만 남은 것은 끝낸다. */
    private fun reclassifying(itemId: Long) {
        jobs.create(ProcessingJob.create(itemId, JobType.ANALYZE, JobReason.CATEGORY_CHANGED, clock.instant()))
    }

    private fun processingItem(): Long = items.put(
        savedItem(
            memberId = memberId,
            processStatus = ProcessStatus.PROCESSING,
            category = null,
            createdAt = SAVED_AT,
        ),
    ).id!!

    /** 작업을 만들어 끝낸다. */
    private fun complete(type: JobType, itemId: Long, reason: JobReason): ProcessingJob {
        val job = jobs.create(ProcessingJob.create(itemId, type, reason, clock.instant()))!!
        jobs.complete(job.id!!, jobs.start(job.id, clock.instant(), clock.instant())!!, clock.instant())
        return jobs.findById(job.id)!!
    }

    private fun cardOf(itemId: Long): ImportCard =
        service.importList(memberId, ImportFilter.ALL, cursor = null, size = 50).items.single { it.itemId == itemId }

    companion object {
        private val SAVED_AT = Instant.parse("2026-12-12T03:00:00Z")
    }
}
