package com.depromeet.checkout.infra.storage.postgresql.job

import com.depromeet.checkout.core.item.SavedItem
import com.depromeet.checkout.core.item.SavedItemRepository
import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.job.ProcessingJobRepository
import com.depromeet.checkout.core.link.CollectLevel
import com.depromeet.checkout.core.link.Platform
import com.depromeet.checkout.infra.storage.postgresql.StorageTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * 재분류(S-9) 작업 조회: 재분류 중인 저장물, 오늘 재분류 요청 수. 재분류 작업은 `ANALYZE` · `CATEGORY_CHANGED` 이고,
 * 메모 자동 분류(`ANALYZE` · `MEMO_CLASSIFY`)는 분류 중으로 함께 보되 요청 수에 세지 않는다.
 */
class JpaProcessingJobReclassifyTest : StorageTest() {
    @Autowired
    private lateinit var jobRepository: ProcessingJobRepository

    @Autowired
    private lateinit var savedItemRepository: SavedItemRepository

    private var sequence = 0

    @Test
    fun `진행 중인 재분류 작업만 찾는다`() {
        val reclassifying = item()
        val queued = item()
        val running = item()
        val finished = item()
        val retrying = item()
        val other = item()
        val pending = create(reclassifying)
        jobRepository.markQueued(create(queued).id!!, NOW)
        jobRepository.start(create(running).id!!, NOW, NOW)
        create(finished).id!!.let { jobRepository.failUnfinished(it, "TEST", null, NOW) }
        jobRepository.create(ProcessingJob.create(retrying, JobType.ANALYZE, JobReason.RETRY, NOW))

        val found = jobRepository.findActiveReclassify(listOf(reclassifying, queued, running, finished, retrying))

        assertEquals(setOf(reclassifying, queued, running), found.map { it.savedItemId }.toSet())
        assertEquals(pending.createdAt, found.single { it.savedItemId == reclassifying }.createdAt)
        assertEquals(emptyList(), jobRepository.findActiveReclassify(listOf(other)))
    }

    @Test
    fun `진행 중인 메모 자동 분류 작업도 분류 중으로 찾는다`() {
        val itemIds = MEMO_CLASSIFY_REASONS.associateBy { item() }
        itemIds.forEach { (itemId, reason) ->
            jobRepository.create(ProcessingJob.create(itemId, JobType.ANALYZE, reason, NOW))
        }

        val found = jobRepository.findActiveReclassify(itemIds.keys)

        assertEquals(itemIds, found.associate { it.savedItemId to it.reason })
    }

    @Test
    fun `오늘 재분류 요청 수에 메모 자동 분류는 세지 않는다`() {
        val itemId = item()
        jobRepository.create(ProcessingJob.create(itemId, JobType.ANALYZE, JobReason.MEMO_CLASSIFY, NOW))

        assertEquals(0, jobRepository.countReclassifySince(setOf(MEMBER), TODAY_START))
    }

    @Test
    fun `저장물을 하나도 주지 않으면 재분류 작업도 없다`() {
        assertEquals(emptyList(), jobRepository.findActiveReclassify(emptyList()))
    }

    @Test
    fun `진행 중인 재분류 작업을 실패로 끝내면 같은 저장물에 새 재분류 작업을 넣을 수 있다`() {
        val itemId = item()
        val stale = create(itemId, at = NOW.minusSeconds(600))
        jobRepository.markQueued(stale.id!!, NOW)

        jobRepository.failUnfinished(stale.id!!, "RECLASSIFY_TIME_LIMIT", null, NOW)
        val next = jobRepository.create(ProcessingJob.create(itemId, JobType.ANALYZE, JobReason.CATEGORY_CHANGED, NOW))

        assertNotNull(next)
        assertEquals(next.id, jobRepository.findLatestAnalyze(itemId)?.id)
    }

    @Test
    fun `가장 최근 정리 작업은 사유와 상관없이 끝난 작업도 보고 벡터 작업은 보지 않는다`() {
        val itemId = item()
        create(itemId, at = NOW.minusSeconds(60)).id!!.let { jobRepository.failUnfinished(it, "TEST", null, NOW) }
        val retry = jobRepository.create(ProcessingJob.create(itemId, JobType.ANALYZE, JobReason.RETRY, NOW))!!
        jobRepository.failUnfinished(retry.id!!, "LATEST", null, NOW.plusSeconds(1))
        jobRepository.create(ProcessingJob.create(itemId, JobType.EMBED, JobReason.MEMO_CHANGED, NOW.plusSeconds(2)))

        val found = jobRepository.findLatestAnalyze(itemId)

        assertEquals(retry.id, found?.id)
        assertEquals(NOW.plusSeconds(1), found?.completedAt)
    }

    @Test
    fun `오늘 재분류 요청 수는 끝난 작업과 지운 저장물까지 그 회원 것만 센다`() {
        val first = item()
        val deleted = item()
        create(first).id!!.let { jobRepository.failUnfinished(it, "TEST", null, NOW) }
        create(first)
        create(deleted)
        savedItemRepository.delete(deleted, NOW)
        create(item(), at = TODAY_START.minusSeconds(1))
        jobRepository.create(ProcessingJob.create(item(), JobType.ANALYZE, JobReason.RETRY, NOW))
        create(item(memberId = OTHER_MEMBER))

        val count = jobRepository.countReclassifySince(setOf(MEMBER), TODAY_START)

        assertEquals(3, count)
    }

    private fun create(savedItemId: Long, at: Instant = NOW): ProcessingJob =
        jobRepository.create(ProcessingJob.create(savedItemId, JobType.ANALYZE, JobReason.CATEGORY_CHANGED, at))!!

    private fun item(memberId: Long = MEMBER): Long {
        val number = ++sequence
        return savedItemRepository.insert(
            SavedItem.create(
                memberId = memberId,
                originalUrl = "https://blog.example.com/reclassify/$number",
                normalizedUrl = "https://blog.example.com/reclassify/$number",
                normalizedUrlHash = number.toString(16).padStart(64, '0'),
                platform = Platform.BLOG,
                collectLevel = CollectLevel.AUTO,
                memo = null,
                now = NOW,
            ),
        ).id
    }

    companion object {
        private val MEMO_CLASSIFY_REASONS = listOf(JobReason.MEMO_CLASSIFY, JobReason.MEMO_WRITTEN)
        private const val MEMBER = 1L
        private const val OTHER_MEMBER = 2L

        /** [NOW](2026-11-21T03:00Z)의 한국 시간 하루 시작. */
        private val TODAY_START: Instant = Instant.parse("2026-11-20T15:00:00Z")
    }
}
