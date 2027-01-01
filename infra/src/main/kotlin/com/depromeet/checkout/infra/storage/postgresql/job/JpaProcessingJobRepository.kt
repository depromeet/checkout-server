package com.depromeet.checkout.infra.storage.postgresql.job

import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobStatus
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.job.ProcessingJobRepository
import com.depromeet.checkout.core.llm.LlmError
import org.springframework.data.domain.Limit
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

@Repository
class JpaProcessingJobRepository(private val jobJpaRepository: ProcessingJobJpaRepository) : ProcessingJobRepository {
    /** 새 작업(PENDING, 시도 0)만 받는다. */
    @Transactional
    override fun create(job: ProcessingJob): ProcessingJob? {
        require(job.id == null && job.status == JobStatus.PENDING && job.attemptCount == 0) { "새 작업만 만든다" }
        val id = jobJpaRepository.insertIfNoDuplicate(
            savedItemId = job.savedItemId,
            jobType = job.jobType.name,
            reason = job.reason.name,
            now = job.createdAt,
            startedAt = job.startedAt,
            groupId = job.groupId,
        ) ?: return null
        return job.copy(id = id)
    }

    @Transactional
    override fun createGroup(jobs: List<ProcessingJob>): List<ProcessingJob> {
        val created = jobs.mapNotNull { create(it) }
        val groupId = created.firstOrNull()?.id ?: return emptyList()
        jobJpaRepository.assignGroup(created.map { it.id!! }, groupId)
        return created.map { it.copy(groupId = groupId) }
    }

    override fun findById(id: Long): ProcessingJob? = jobJpaRepository.findById(id).orElse(null)?.toDomain()

    @Transactional
    override fun markQueued(id: Long, now: Instant): Int = jobJpaRepository.markQueued(id, now)

    @Transactional
    override fun start(id: Long, staleBefore: Instant, now: Instant): Int? =
        jobJpaRepository.start(id, staleBefore, now)

    @Transactional
    override fun complete(id: Long, attempt: Int, now: Instant): Int = jobJpaRepository.complete(id, attempt, now)

    @Transactional
    override fun requeue(id: Long, attempt: Int, errorCode: String, errorDetail: String?, now: Instant): Int =
        jobJpaRepository.finishAttemptWithError(id, attempt, JobStatus.QUEUED, errorCode, errorDetail, null, now)

    @Transactional
    override fun fail(id: Long, attempt: Int, errorCode: String, errorDetail: String?, now: Instant): Int =
        jobJpaRepository.finishAttemptWithError(id, attempt, JobStatus.FAILED, errorCode, errorDetail, now, now)

    @Transactional
    override fun failUnfinished(id: Long, errorCode: String, errorDetail: String?, now: Instant): Int =
        jobJpaRepository.failUnfinished(id, errorCode, errorDetail, now)

    override fun findStale(queuedBefore: Instant, runningBefore: Instant, limit: Int): List<ProcessingJob> =
        jobJpaRepository.findStale(queuedBefore, runningBefore, Limit.of(limit)).map { it.toDomain() }

    @Transactional
    override fun markRepublished(id: Long, queuedBefore: Instant, now: Instant): Int =
        jobJpaRepository.markRepublished(id, queuedBefore, now)

    override fun existsWaitingSingle(since: Instant): Boolean = jobJpaRepository.existsWaitingSingle(since)

    override fun countInFlightAfterWaiting(): Int = jobJpaRepository.countInFlightAfterWaiting().toInt()

    override fun findNextWaiting(now: Instant, limit: Int): List<ProcessingJob> =
        jobJpaRepository.findNextWaiting(now, limit).map { it.toDomain() }

    override fun findAutoRetried(savedItemIds: Collection<Long>): Set<Long> =
        if (savedItemIds.isEmpty()) emptySet() else jobJpaRepository.findAutoRetried(savedItemIds).toSet()

    override fun findLatestAnalyzeCreatedAt(savedItemIds: Collection<Long>): Map<Long, Instant> =
        if (savedItemIds.isEmpty()) {
            emptyMap()
        } else {
            jobJpaRepository.findLatestAnalyzeCreatedAt(savedItemIds).associate { it.savedItemId to it.createdAt }
        }

    override fun findActive(savedItemId: Long): List<ProcessingJob> =
        jobJpaRepository.findBySavedItemIdAndStatusInOrderById(savedItemId, JobStatus.ACTIVE).map { it.toDomain() }

    override fun findSavedItemIdsWithActiveProcessing(
        startedUntil: Instant,
        requestedUntil: Instant,
        limit: Int,
    ): List<Long> = jobJpaRepository.findSavedItemIdsWithActiveProcessing(startedUntil, requestedUntil, limit)

    override fun findLatestProcessing(savedItemId: Long): ProcessingJob? =
        jobJpaRepository.findFirstBySavedItemIdAndReasonInOrderByIdDesc(savedItemId, PROCESSING_REASONS)?.toDomain()

    override fun existsActiveAnalyze(savedItemId: Long): Boolean = jobJpaRepository.existsActiveAnalyze(savedItemId)

    override fun existsActiveEmbed(savedItemId: Long): Boolean = jobJpaRepository.existsActiveEmbed(savedItemId)

    override fun findWithActiveEmbed(savedItemIds: Collection<Long>): Set<Long> =
        if (savedItemIds.isEmpty()) emptySet() else jobJpaRepository.findWithActiveEmbed(savedItemIds).toSet()

    override fun findActiveReclassify(savedItemIds: Collection<Long>): List<ProcessingJob> =
        if (savedItemIds.isEmpty()) {
            emptyList()
        } else {
            jobJpaRepository.findActiveReclassify(savedItemIds).map {
                it.toDomain()
            }
        }

    override fun findUnsettledByMember(memberId: Long): List<ProcessingJob> =
        jobJpaRepository.findUnsettledByMember(memberId).map { it.toDomain() }

    override fun findActiveRetry(savedItemIds: Collection<Long>): List<ProcessingJob> = if (savedItemIds.isEmpty()) {
        emptyList()
    } else {
        jobJpaRepository.findActiveRetry(savedItemIds).map { it.toDomain() }
    }

    override fun findLatestAnalyze(savedItemId: Long): ProcessingJob? =
        jobJpaRepository.findFirstBySavedItemIdAndJobTypeOrderByIdDesc(savedItemId, JobType.ANALYZE)
            ?.toDomain()

    override fun findLatestAnalyzes(savedItemIds: Collection<Long>): List<ProcessingJob> = if (savedItemIds.isEmpty()) {
        emptyList()
    } else {
        jobJpaRepository.findLatestAnalyzes(savedItemIds).map { it.toDomain() }
    }

    override fun findProcessingAnalyzeBefore(savedItemId: Long, jobId: Long): ProcessingJob? =
        jobJpaRepository.findFirstBySavedItemIdAndJobTypeAndReasonInAndIdLessThanOrderByIdDesc(
            savedItemId,
            JobType.ANALYZE,
            PROCESSING_REASONS,
            jobId,
        )?.toDomain()

    override fun findEmbeds(savedItemId: Long): List<ProcessingJob> =
        jobJpaRepository.findBySavedItemIdAndJobTypeOrderByIdDesc(savedItemId, JobType.EMBED).map { it.toDomain() }

    override fun existsMemoWrittenResult(savedItemId: Long): Boolean =
        jobJpaRepository.existsMemoWrittenResult(savedItemId)

    override fun countMemoWrittenSince(memberIds: Collection<Long>, since: Instant): Long =
        jobJpaRepository.countMemoWrittenSince(memberIds, since)

    override fun findMemoWrittenSince(memberIds: Collection<Long>, since: Instant): List<ProcessingJob> =
        jobJpaRepository.findMemoWrittenSince(memberIds, since).map { it.toDomain() }

    override fun countRetrySince(memberIds: Collection<Long>, since: Instant): Long =
        jobJpaRepository.countRetrySince(memberIds, since)

    override fun findLatestLlmLimitFailedAt(savedItemIds: Collection<Long>): Map<Long, Instant> =
        if (savedItemIds.isEmpty()) {
            emptyMap()
        } else {
            jobJpaRepository.findLatestLlmLimitFailedAt(savedItemIds, LlmError.LLM_LIMIT_EXCEEDED.name).associate {
                it.savedItemId to
                    it.completedAt
            }
        }

    @Transactional
    override fun purge(savedItemIds: Collection<Long>): Int =
        if (savedItemIds.isEmpty()) 0 else jobJpaRepository.deleteBySavedItemIds(savedItemIds)

    companion object {
        /** 처음 정리 · 다시 정리의 사유. */
        private val PROCESSING_REASONS = JobReason.entries.filter { it.isProcessing }
    }
}
