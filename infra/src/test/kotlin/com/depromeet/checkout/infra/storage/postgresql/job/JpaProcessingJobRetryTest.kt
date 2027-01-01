package com.depromeet.checkout.infra.storage.postgresql.job

import com.depromeet.checkout.core.item.SavedItem
import com.depromeet.checkout.core.item.SavedItemRepository
import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.job.ProcessingJobRepository
import com.depromeet.checkout.core.link.CollectLevel
import com.depromeet.checkout.core.link.Platform
import com.depromeet.checkout.core.llm.LlmError
import com.depromeet.checkout.infra.storage.postgresql.StorageTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Instant
import kotlin.test.assertEquals

/** 다시 정리(I-3) 작업 조회: 진행 중인 다시 정리 작업, 오늘 다시 정리 요청 수, 마지막으로 LLM 사용량 상한으로 실패한 작업이 끝난 시각. 다시 정리 작업은 `ANALYZE` · `RETRY` 다. */
class JpaProcessingJobRetryTest : StorageTest() {
    @Autowired
    private lateinit var jobRepository: ProcessingJobRepository

    @Autowired
    private lateinit var savedItemRepository: SavedItemRepository

    private var sequence = 0

    @Test
    fun `오늘 다시 정리 요청 수는 끝난 작업과 지운 저장물까지 그 회원 것만 센다`() {
        val first = item()
        val deleted = item()
        failed(create(first, JobReason.RETRY), NOW)
        create(first, JobReason.RETRY)
        create(deleted, JobReason.RETRY)
        savedItemRepository.delete(deleted, NOW)
        create(item(), JobReason.RETRY, at = TODAY_START.minusSeconds(1))
        create(item(), JobReason.INITIAL)
        create(item(), JobReason.CATEGORY_CHANGED)
        create(item(memberId = OTHER_MEMBER), JobReason.RETRY)

        val count = jobRepository.countRetrySince(setOf(MEMBER), TODAY_START)

        assertEquals(3, count)
    }

    @Test
    fun `오늘 다시 정리 요청 수는 여러 회원의 것을 함께 센다`() {
        create(item(), JobReason.RETRY)
        create(item(memberId = REJOINED_MEMBER), JobReason.RETRY)
        create(item(memberId = OTHER_MEMBER), JobReason.RETRY)

        val count = jobRepository.countRetrySince(setOf(MEMBER, REJOINED_MEMBER), TODAY_START)

        assertEquals(2, count)
    }

    @Test
    fun `회원의 지우지 않은 저장물에 진행 중인 작업을 종류와 사유에 상관없이 찾는다`() {
        val first = item()
        val deleted = item()
        val expected = listOf(
            create(first, JobReason.CATEGORY_CHANGED),
            create(first, JobReason.MEMO_CHANGED, type = JobType.EMBED),
            create(item(), JobReason.INITIAL).also { jobRepository.markQueued(it.id!!, NOW) },
            create(item(), JobReason.RETRY).also { jobRepository.start(it.id!!, NOW, NOW) },
        )
        create(deleted, JobReason.RETRY)
        savedItemRepository.delete(deleted, NOW)
        failed(create(item(), JobReason.RETRY), NOW)
        create(item(memberId = OTHER_MEMBER), JobReason.RETRY)

        val found = jobRepository.findUnsettledByMember(MEMBER)

        assertEquals(expected.map { it.id }.toSet(), found.map { it.id }.toSet())
    }

    @Test
    fun `가장 최근 정리 작업이 실패한 자동 분류이면 끝난 작업도 함께 찾는다`() {
        val memoClassified = item()
        val classifiedAgain = item()
        failed(create(memoClassified, JobReason.CATEGORY_CHANGED), NOW)
        val expected = listOf(
            create(memoClassified, JobReason.MEMO_CLASSIFY),
            create(item(), JobReason.CATEGORY_CHANGED),
            create(item(), JobReason.MEMO_WRITTEN),
        ).onEach { failed(it, NOW) }
        failed(create(classifiedAgain, JobReason.CATEGORY_CHANGED), NOW)
        failed(create(classifiedAgain, JobReason.RETRY), NOW)

        val found = jobRepository.findUnsettledByMember(MEMBER)

        assertEquals(expected.map { it.id!! }, found.map { it.id!! }.sorted())
    }

    @Test
    fun `진행 중인 다시 정리 작업을 정리 · 벡터 모두 찾는다`() {
        val analyzing = item()
        val embedding = item()
        val finished = item()
        val other = item()
        val analyze = create(analyzing, JobReason.RETRY)
        jobRepository.markQueued(create(embedding, JobReason.RETRY, type = JobType.EMBED).id!!, NOW)
        failed(create(finished, JobReason.RETRY), NOW)
        create(other, JobReason.INITIAL)
        create(other, JobReason.MEMO_CHANGED, type = JobType.EMBED)

        val found = jobRepository.findActiveRetry(listOf(analyzing, embedding, finished, other))

        assertEquals(
            setOf(analyzing to JobType.ANALYZE, embedding to JobType.EMBED),
            found.map { it.savedItemId to it.jobType }.toSet(),
        )
        assertEquals(analyze.createdAt, found.single { it.savedItemId == analyzing }.createdAt)
        assertEquals(emptyList(), jobRepository.findActiveRetry(emptyList()))
    }

    @Test
    fun `진행 중인 벡터 작업이 있는지 사유를 가리지 않고 본다`() {
        val memoEmbedding = item()
        val analyzing = item()
        val embedFinished = item()
        jobRepository.markQueued(create(memoEmbedding, JobReason.MEMO_CHANGED, type = JobType.EMBED).id!!, NOW)
        create(analyzing, JobReason.RETRY)
        failed(create(embedFinished, JobReason.RETRY, type = JobType.EMBED), NOW)

        assertEquals(true, jobRepository.existsActiveEmbed(memoEmbedding))
        assertEquals(false, jobRepository.existsActiveEmbed(analyzing))
        assertEquals(false, jobRepository.existsActiveEmbed(embedFinished))
    }

    @Test
    fun `저장물마다 마지막으로 LLM 사용량 상한으로 실패한 작업이 끝난 시각을 준다`() {
        val retried = item()
        val once = item()
        failed(create(retried, JobReason.INITIAL), EARLIER)
        failed(create(retried, JobReason.MEMO_CHANGED, type = JobType.EMBED), NOW)
        failed(create(once, JobReason.INITIAL), EARLIER)

        val failedAt = jobRepository.findLatestLlmLimitFailedAt(listOf(retried, once))

        assertEquals(mapOf(retried to NOW, once to EARLIER), failedAt)
    }

    @Test
    fun `다른 이유로 실패한 작업과 끝나지 않은 작업은 보지 않는다`() {
        val otherError = item()
        val running = item()
        failed(create(otherError, JobReason.RETRY), NOW, errorCode = "LINK_TIMEOUT")
        create(running, JobReason.INITIAL)

        assertEquals(emptyMap(), jobRepository.findLatestLlmLimitFailedAt(listOf(otherError, running)))
    }

    @Test
    fun `카테고리만 고르는 자동 분류 작업의 실패는 보지 않는다`() {
        val memoClassified = item()
        val reclassified = item()
        failed(create(memoClassified, JobReason.INITIAL), EARLIER)
        failed(create(memoClassified, JobReason.MEMO_CLASSIFY), NOW)
        failed(create(memoClassified, JobReason.MEMO_WRITTEN), NOW)
        failed(create(reclassified, JobReason.CATEGORY_CHANGED), NOW)

        val failedAt = jobRepository.findLatestLlmLimitFailedAt(listOf(memoClassified, reclassified))

        assertEquals(mapOf(memoClassified to EARLIER), failedAt)
    }

    @Test
    fun `저장물을 하나도 주지 않으면 실패한 시각도 없다`() {
        assertEquals(emptyMap(), jobRepository.findLatestLlmLimitFailedAt(emptyList()))
    }

    private fun create(
        savedItemId: Long,
        reason: JobReason,
        at: Instant = NOW,
        type: JobType = JobType.ANALYZE,
    ): ProcessingJob = jobRepository.create(ProcessingJob.create(savedItemId, type, reason, at))!!

    private fun failed(job: ProcessingJob, at: Instant, errorCode: String = LlmError.LLM_LIMIT_EXCEEDED.name) {
        jobRepository.failUnfinished(job.id!!, errorCode, null, at)
    }

    private fun item(memberId: Long = MEMBER): Long {
        val number = ++sequence
        return savedItemRepository.insert(
            SavedItem.create(
                memberId = memberId,
                originalUrl = "https://blog.example.com/retry/$number",
                normalizedUrl = "https://blog.example.com/retry/$number",
                normalizedUrlHash = number.toString(16).padStart(64, '0'),
                platform = Platform.BLOG,
                collectLevel = CollectLevel.AUTO,
                memo = null,
                now = NOW,
            ),
        ).id
    }

    companion object {
        private const val MEMBER = 1L
        private const val OTHER_MEMBER = 2L
        private const val REJOINED_MEMBER = 3L

        /** [NOW](2026-11-21T03:00Z)의 한국 시간 하루 시작. */
        private val TODAY_START: Instant = Instant.parse("2026-11-20T15:00:00Z")
        private val EARLIER: Instant = Instant.parse("2026-11-20T01:00:00Z")
    }
}
