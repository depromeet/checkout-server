package com.depromeet.checkout.infra.storage.postgresql.job

import com.depromeet.checkout.core.item.Category
import com.depromeet.checkout.core.item.CategorySource
import com.depromeet.checkout.core.item.ItemFailReason
import com.depromeet.checkout.core.item.ProcessStatus
import com.depromeet.checkout.core.item.SavedItem
import com.depromeet.checkout.core.item.SavedItemRepository
import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobStatus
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

/** 정리 5분 마감(`ProcessingDeadline`) 예약 작업이 쓰는 조회와 저장물 정리 실패 처리. */
class JpaProcessingDeadlineTest : StorageTest() {
    @Autowired
    private lateinit var jobRepository: ProcessingJobRepository

    @Autowired
    private lateinit var savedItemRepository: SavedItemRepository

    private var sequence = 0

    @Test
    fun `마감 후보는 그 시각까지 만든 진행 중인 처음 정리 · 다시 정리 · 벡터 작업이 있는 저장물이다`() {
        val waiting = item().also { create(it, JobReason.INITIAL, at = EARLIER) }
        val retryAtCutoff = item().also { create(it, JobReason.RETRY, at = CUTOFF) }
        val memoEmbedding = item().also { create(it, JobReason.MEMO_CHANGED, at = EARLIER, type = JobType.EMBED) }
        val autoRetry = item().also { create(it, JobReason.AUTO_RETRY, at = EARLIER) }
        val recent = item().also { create(it, JobReason.INITIAL, at = CUTOFF.plusMillis(1)) }
        val finished = item().also { failed(create(it, JobReason.INITIAL, at = EARLIER)) }
        val reclassifying = item().also { create(it, JobReason.CATEGORY_CHANGED, at = EARLIER) }
        val memoClassifying = item().also { create(it, JobReason.MEMO_CLASSIFY, at = EARLIER) }

        val found = jobRepository.findSavedItemIdsWithActiveProcessing(CUTOFF, limit = 100)

        assertEquals(listOf(waiting, memoEmbedding, autoRetry, retryAtCutoff), found)
        listOf(recent, finished, reclassifying, memoClassifying).forEach { assertEquals(false, it in found) }
    }

    @Test
    fun `마감 후보는 저장물마다 한 번이고 오래된 작업 순서로 수를 넘지 않는다`() {
        val twoJobs = item().also {
            create(it, JobReason.INITIAL, at = EARLIER)
            create(it, JobReason.INITIAL, at = EARLIER.plusSeconds(1), type = JobType.EMBED)
        }
        val later = item().also { create(it, JobReason.INITIAL, at = EARLIER.plusSeconds(2)) }

        assertEquals(listOf(twoJobs, later), jobRepository.findSavedItemIdsWithActiveProcessing(CUTOFF, limit = 100))
        assertEquals(listOf(twoJobs), jobRepository.findSavedItemIdsWithActiveProcessing(CUTOFF, limit = 1))
    }

    @Test
    fun `처음 정리 · 다시 정리의 벡터 작업은 그 저장물의 가장 최근 정리 작업을 만든 때로 마감 후보를 고른다`() {
        val lateEmbed = item().also {
            failed(create(it, JobReason.RETRY, at = EARLIER))
            create(it, JobReason.RETRY, at = CUTOFF.plusMillis(1), type = JobType.EMBED)
        }
        val recentRequest = item().also {
            failed(create(it, JobReason.RETRY, at = CUTOFF.plusMillis(1)))
            create(it, JobReason.RETRY, at = EARLIER, type = JobType.EMBED)
        }
        val recentAutoRetry = item().also {
            failed(create(it, JobReason.AUTO_RETRY, at = CUTOFF.plusMillis(1)))
            create(it, JobReason.AUTO_RETRY, at = EARLIER, type = JobType.EMBED)
        }
        val memoEditAfterRetry = item().also {
            failed(create(it, JobReason.RETRY, at = EARLIER))
            create(it, JobReason.MEMO_CHANGED, at = CUTOFF.plusMillis(1), type = JobType.EMBED)
        }

        val found = jobRepository.findSavedItemIdsWithActiveProcessing(CUTOFF, limit = 100)

        assertEquals(true, lateEmbed in found)
        assertEquals(false, recentRequest in found)
        assertEquals(false, recentAutoRetry in found)
        assertEquals(false, memoEditAfterRetry in found)
    }

    @Test
    fun `다시 정리를 이어받은 메모 벡터 작업은 다시 정리를 요청한 때로 마감 후보를 고른다`() {
        val handedOver = item().also {
            done(create(it, JobReason.RETRY, at = EARLIER), at = EARLIER.plusSeconds(10))
            val retryEmbed = create(it, JobReason.RETRY, at = EARLIER.plusSeconds(10), type = JobType.EMBED)
            val attempt = jobRepository.start(retryEmbed.id!!, NOW, EARLIER.plusSeconds(11))!!
            // 다시 정리의 벡터를 만드는 동안 메모를 고쳤다. 앞 벡터 작업은 저장 없이 끝나고 메모 벡터 작업이 마무리한다.
            create(it, JobReason.MEMO_CHANGED, at = CUTOFF.plusMillis(1), type = JobType.EMBED)
            jobRepository.complete(retryEmbed.id!!, attempt, CUTOFF.plusSeconds(1))
        }

        val found = jobRepository.findSavedItemIdsWithActiveProcessing(CUTOFF, limit = 100)

        assertEquals(true, handedOver in found)
    }

    @Test
    fun `다시 정리가 끝난 뒤 메모를 고쳐 만든 벡터 작업은 만든 때로 마감 후보를 고른다`() {
        val retryEnded = item().also {
            done(create(it, JobReason.RETRY, at = EARLIER), at = EARLIER.plusSeconds(10))
            val retryEmbed = create(it, JobReason.RETRY, at = EARLIER.plusSeconds(10), type = JobType.EMBED)
            jobRepository.failUnfinished(retryEmbed.id!!, "LLM_LIMIT_EXCEEDED", null, EARLIER.plusSeconds(20))
            create(it, JobReason.MEMO_CHANGED, at = CUTOFF.plusMillis(1), type = JobType.EMBED)
        }

        val found = jobRepository.findSavedItemIdsWithActiveProcessing(CUTOFF, limit = 100)

        assertEquals(false, retryEnded in found)
    }

    @Test
    fun `정리 중에 메모 자동 분류 작업이 더 늦게 만들어져도 정리를 요청한 때로 마감 후보를 고른다`() {
        val memoClassified = item().also {
            done(create(it, JobReason.INITIAL, at = EARLIER), at = EARLIER.plusSeconds(10))
            create(it, JobReason.INITIAL, at = EARLIER.plusSeconds(10), type = JobType.EMBED)
            create(it, JobReason.MEMO_CLASSIFY, at = CUTOFF.plusMillis(1))
        }

        val found = jobRepository.findSavedItemIdsWithActiveProcessing(CUTOFF, limit = 100)

        assertEquals(true, memoClassified in found)
    }

    @Test
    fun `다시 동의해 벡터 작업만 다시 넣은 저장물은 이어진 때로 마감 후보를 고른다`() {
        val resumed = item().also {
            done(create(it, JobReason.INITIAL, at = EARLIER), at = EARLIER.plusSeconds(10))
            done(create(it, JobReason.INITIAL, at = EARLIER.plusSeconds(10), type = JobType.EMBED), at = CUTOFF)
            create(it, JobReason.INITIAL, at = CUTOFF.plusMillis(1), type = JobType.EMBED)
        }

        val found = jobRepository.findSavedItemIdsWithActiveProcessing(CUTOFF, limit = 100)
        val foundLater = jobRepository.findSavedItemIdsWithActiveProcessing(CUTOFF.plusMillis(1), limit = 100)

        assertEquals(false, resumed in found)
        assertEquals(true, resumed in foundLater)
    }

    @Test
    fun `자동으로 한 번 더 하는 정리를 이어받은 메모 벡터 작업도 그 정리 작업을 만든 때로 마감 후보를 고른다`() {
        val handedOver = item().also {
            done(create(it, JobReason.AUTO_RETRY, at = EARLIER), at = EARLIER.plusSeconds(10))
            create(it, JobReason.MEMO_CHANGED, at = CUTOFF.plusMillis(1), type = JobType.EMBED)
        }

        val found = jobRepository.findSavedItemIdsWithActiveProcessing(CUTOFF, limit = 100)

        assertEquals(true, handedOver in found)
    }

    @Test
    fun `정리 중에 메모를 써서 시작한 분류 작업이 더 늦게 만들어져도 정리를 요청한 때로 마감 후보를 고른다`() {
        val memoWritten = item().also {
            done(create(it, JobReason.INITIAL, at = EARLIER), at = EARLIER.plusSeconds(10))
            create(it, JobReason.INITIAL, at = EARLIER.plusSeconds(10), type = JobType.EMBED)
            create(it, JobReason.MEMO_WRITTEN, at = CUTOFF.plusMillis(1))
        }

        val found = jobRepository.findSavedItemIdsWithActiveProcessing(CUTOFF, limit = 100)

        assertEquals(true, memoWritten in found)
    }

    @Test
    fun `자동으로 한 번 더 하는 정리의 벡터 작업만 다시 넣은 저장물도 이어진 때로 마감 후보를 고른다`() {
        val resumed = item().also {
            done(create(it, JobReason.AUTO_RETRY, at = EARLIER), at = EARLIER.plusSeconds(10))
            done(create(it, JobReason.AUTO_RETRY, at = EARLIER.plusSeconds(10), type = JobType.EMBED), at = CUTOFF)
            create(it, JobReason.AUTO_RETRY, at = CUTOFF.plusMillis(1), type = JobType.EMBED)
        }

        val found = jobRepository.findSavedItemIdsWithActiveProcessing(CUTOFF, limit = 100)
        val foundLater = jobRepository.findSavedItemIdsWithActiveProcessing(CUTOFF.plusMillis(1), limit = 100)

        assertEquals(false, resumed in found)
        assertEquals(true, resumed in foundLater)
    }

    @Test
    fun `저장물의 진행 중인 작업을 종류와 사유를 가리지 않고 찾는다`() {
        val itemId = item()
        val analyze = create(itemId, JobReason.INITIAL)
        val embed = create(itemId, JobReason.MEMO_CHANGED, type = JobType.EMBED)
        failed(create(item(), JobReason.INITIAL))

        val active = jobRepository.findActive(itemId)

        assertEquals(listOf(analyze.id, embed.id), active.map { it.id })
    }

    @Test
    fun `진행 중인 작업에는 발행한 작업과 실행 중인 작업이 들고 같은 저장물의 끝난 작업은 빠진다`() {
        val itemId = item()
        failed(create(itemId, JobReason.INITIAL))
        val completed = create(itemId, JobReason.INITIAL)
        jobRepository.complete(completed.id!!, jobRepository.start(completed.id!!, NOW, NOW)!!, NOW)
        val running = create(itemId, JobReason.RETRY)
        jobRepository.start(running.id!!, NOW, NOW)
        val queued = create(itemId, JobReason.MEMO_CHANGED, type = JobType.EMBED)
        jobRepository.markQueued(queued.id!!, NOW)

        val active = jobRepository.findActive(itemId)

        assertEquals(
            listOf(running.id to JobStatus.RUNNING, queued.id to JobStatus.QUEUED),
            active.map { it.id to it.status },
        )
    }

    @Test
    fun `지우지 않은 정리 중 저장물을 찾는다`() {
        val processing = item(ProcessStatus.PROCESSING)
        val deleted = item(ProcessStatus.PROCESSING).also { savedItemRepository.delete(it, NOW) }
        item(ProcessStatus.PENDING)
        item(ProcessStatus.FAILED)

        val found = savedItemRepository.findProcessingIds(limit = 100)

        assertEquals(listOf(processing), found)
        assertEquals(false, deleted in found)
    }

    @Test
    fun `마감은 정리 전 · 정리 중 · 정리 실패 저장물을 일시적 오류로 바꾼다`() {
        val items = listOf(ProcessStatus.PENDING, ProcessStatus.PROCESSING, ProcessStatus.FAILED).map { item(it) }

        val changed = items.map { savedItemRepository.failByDeadline(it, NOW) }

        assertEquals(listOf(1, 1, 1), changed)
        items.forEach {
            val saved = savedItemRepository.findById(it)!!
            assertEquals(ProcessStatus.FAILED, saved.processStatus)
            assertEquals(ItemFailReason.TEMPORARY, saved.failCode)
            assertEquals(Category.ETC to CategorySource.AI, saved.category to saved.categorySource)
        }
    }

    @Test
    fun `마감은 직접 고른 카테고리를 바꾸지 않는다`() {
        val itemId = item(ProcessStatus.FAILED)
        savedItemRepository.changeCategory(itemId, Category.PLACE, NOW)

        savedItemRepository.failByDeadline(itemId, NOW)

        val saved = savedItemRepository.findById(itemId)!!
        assertEquals(Category.PLACE to CategorySource.USER, saved.category to saved.categorySource)
    }

    @Test
    fun `마감은 그사이 정리 완료가 됐거나 지운 저장물을 바꾸지 않는다`() {
        val done = item(ProcessStatus.DONE)
        val deleted = item(ProcessStatus.PROCESSING).also { savedItemRepository.delete(it, NOW) }

        assertEquals(0, savedItemRepository.failByDeadline(done, NOW))
        assertEquals(0, savedItemRepository.failByDeadline(deleted, NOW))
        assertEquals(ProcessStatus.DONE, savedItemRepository.findById(done)!!.processStatus)
    }

    @Test
    fun `정리 작업이 실행을 잡으면 정리 전 저장물만 정리 중으로 바꾼다`() {
        val pending = item(ProcessStatus.PENDING)
        val failed = item(ProcessStatus.FAILED)
        val deleted = item(ProcessStatus.PENDING).also { savedItemRepository.delete(it, NOW) }

        val changed = listOf(pending, failed, deleted).map { savedItemRepository.startProcessing(it, NOW) }

        assertEquals(listOf(1, 0, 0), changed)
        assertEquals(ProcessStatus.PROCESSING, savedItemRepository.findById(pending)!!.processStatus)
        assertEquals(ProcessStatus.FAILED, savedItemRepository.findById(failed)!!.processStatus)
    }

    private fun create(
        savedItemId: Long,
        reason: JobReason,
        at: Instant = NOW,
        type: JobType = JobType.ANALYZE,
    ): ProcessingJob = jobRepository.create(ProcessingJob.create(savedItemId, type, reason, at))!!

    private fun done(job: ProcessingJob, at: Instant) {
        jobRepository.complete(job.id!!, jobRepository.start(job.id!!, at, at)!!, at)
    }

    private fun failed(job: ProcessingJob) {
        jobRepository.failUnfinished(job.id!!, "LINK_TIMEOUT", null, NOW)
    }

    private fun item(status: ProcessStatus = ProcessStatus.PENDING): Long {
        val number = ++sequence
        val id = savedItemRepository.insert(
            SavedItem.create(
                memberId = MEMBER,
                originalUrl = "https://blog.example.com/deadline/$number",
                normalizedUrl = "https://blog.example.com/deadline/$number",
                normalizedUrlHash = number.toString(16).padStart(64, '0'),
                platform = Platform.BLOG,
                collectLevel = CollectLevel.AUTO,
                memo = null,
                now = NOW,
            ),
        ).id
        if (status != ProcessStatus.PENDING) {
            val failCode = ItemFailReason.DAILY_LIMIT.takeIf { status == ProcessStatus.FAILED }
            savedItemRepository.updateProcessStatus(id, status, failCode, NOW)
        }
        return id
    }

    companion object {
        private const val MEMBER = 1L
        private val CUTOFF: Instant = NOW.minusSeconds(300)
        private val EARLIER: Instant = CUTOFF.minusSeconds(60)
    }
}
