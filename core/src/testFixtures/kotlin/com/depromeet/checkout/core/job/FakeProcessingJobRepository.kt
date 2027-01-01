package com.depromeet.checkout.core.job

import com.depromeet.checkout.core.llm.LlmError
import java.time.Instant

/**
 * [ProcessingJobRepository] 의 가짜 구현. 실제 구현(JpaProcessingJobRepository)의 조건부 UPDATE 와 같은 조건으로 상태를 바꾼다.
 * 워커 테스트에서 여러 스레드가 함께 쓰므로 메서드를 동기화한다.
 *
 * 실제 구현은 저장물 테이블과 이어 회원별로 센다. 가짜는 [memberOf] 로 저장물의 회원을 찾는다(지운 저장물도 찾아야 한다).
 */
class FakeProcessingJobRepository(private val memberOf: (savedItemId: Long) -> Long? = { null }) :
    ProcessingJobRepository {
    private val jobs = linkedMapOf<Long, ProcessingJob>()
    private var nextId = 1L

    /** 있으면 [create] 가 이 예외를 던진다. DB 장애를 흉내 낸다. */
    var createFailure: RuntimeException? = null

    /** [create] 가 받은 작업에 이 함수가 예외를 돌려주면 그 예외를 던진다. 특정 작업만 DB 장애를 흉내 낼 때 쓴다. */
    var createFailureFor: (ProcessingJob) -> RuntimeException? = { null }

    /** [failUnfinished] 가 갱신하기 직전에 부른다. 다른 쪽(워커)이 그사이 작업을 끝내는 경합을 흉내 낸다. */
    var beforeFailUnfinished: ((id: Long, now: Instant) -> Unit)? = null

    /** [findLatestAnalyze] 가 읽은 직후에 부른다. 읽는 사이 다른 쪽(워커)이 작업 상태를 넘기는 경합을 흉내 낸다. */
    var afterFindLatestAnalyze: ((savedItemId: Long) -> Unit)? = null

    @Synchronized
    override fun create(job: ProcessingJob): ProcessingJob? {
        createFailure?.let { throw it }
        createFailureFor(job)?.let { throw it }
        require(job.id == null && job.status == JobStatus.PENDING && job.attemptCount == 0) { "새 작업만 만든다" }
        // 실제 구현의 부분 유일 인덱스: ANALYZE 는 진행 중, EMBED 는 대기 중인 작업이 있으면 만들지 않는다.
        val blocking = if (job.jobType == JobType.ANALYZE) JobStatus.ACTIVE else WAITING
        val duplicate = jobs.values.any {
            it.savedItemId == job.savedItemId && it.jobType == job.jobType && it.status in blocking
        }
        if (duplicate) return null
        val saved = job.copy(id = nextId++)
        jobs[saved.id!!] = saved
        return saved
    }

    @Synchronized
    override fun createGroup(jobs: List<ProcessingJob>): List<ProcessingJob> {
        val created = jobs.mapNotNull { create(it) }
        val groupId = created.firstOrNull()?.id
        return created.map { job -> job.copy(groupId = groupId).also { this.jobs[it.id!!] = it } }
    }

    @Synchronized
    override fun existsWaitingSingle(since: Instant): Boolean = jobs.values.any {
        it.status in WAITING && !it.fromWaiting() && it.attemptCount == 0 && !it.statusChangedAt.isBefore(since)
    }

    @Synchronized
    override fun countInFlightAfterWaiting(): Int = jobs.values.count {
        it.status.isActive && it.fromWaiting() && !it.isWaitingForTurn()
    }

    @Synchronized
    override fun findNextWaiting(now: Instant, limit: Int): List<ProcessingJob> {
        val waiting = jobs.values.filter { it.isWaitingForTurn() }
        val groups = jobs.values.filter { it.status.isActive && it.groupId != null }.groupBy { it.groupId!! }
        val current = groups.entries.minWithOrNull(
            compareBy({ (_, jobs) -> jobs.all { it.isWaitingForTurn() && it.startedAt == null } }, { it.key }),
        )?.key
        val inGroup = waiting.filter { it.groupId != null && it.groupId == current }.sortedBy { it.id }
        val due = waiting.filter { it.groupId == null && !it.createdAt.isAfter(now) }
            .sortedWith(compareBy({ it.createdAt }, { it.id }))
        return (inGroup + due).take(limit)
    }

    /** 차례를 기다리던 작업이거나 거기에 이어진 벡터 작업인가. */
    private fun ProcessingJob.fromWaiting() = groupId != null || reason == JobReason.AUTO_RETRY

    private fun ProcessingJob.isWaitingForTurn() = waitsForTurn && status == JobStatus.PENDING

    @Synchronized
    override fun findAutoRetried(savedItemIds: Collection<Long>): Set<Long> =
        jobs.values.filter { it.savedItemId in savedItemIds && it.reason == JobReason.AUTO_RETRY }
            .map { it.savedItemId }.toSet()

    @Synchronized
    override fun findLatestAnalyzes(savedItemIds: Collection<Long>): List<ProcessingJob> = jobs.values
        .filter { it.savedItemId in savedItemIds && it.jobType == JobType.ANALYZE }
        .groupBy { it.savedItemId }
        .map { (_, jobs) -> jobs.maxBy { it.id!! } }

    @Synchronized
    override fun findById(id: Long): ProcessingJob? = jobs[id]

    /** 테스트 확인용. 만든 순서대로 모든 작업. */
    fun all(): List<ProcessingJob> = jobs.values.toList()

    @Synchronized
    override fun markQueued(id: Long, now: Instant): Int = update(id, { it.status == JobStatus.PENDING }) {
        it.copy(status = JobStatus.QUEUED, statusChangedAt = now)
    }

    /** 있으면 [start] 가 이 예외를 던진다. 실행을 잡는 저장소 오류를 흉내 낸다. */
    @Volatile
    var startFailure: RuntimeException? = null

    @Synchronized
    override fun start(id: Long, staleBefore: Instant, now: Instant): Int? {
        startFailure?.let { throw it }
        val updated = update(id, {
            it.status == JobStatus.PENDING ||
                it.status == JobStatus.QUEUED ||
                (it.status == JobStatus.RUNNING && it.statusChangedAt.isBefore(staleBefore))
        }) {
            it.copy(
                status = JobStatus.RUNNING,
                attemptCount = it.attemptCount + 1,
                statusChangedAt = now,
                startedAt = it.countedFrom ?: now,
            )
        }
        if (updated == 0) return null
        val started = jobs.getValue(id)
        jobs.values.filter {
            it.groupId != null &&
                it.groupId == started.groupId &&
                it.status.isActive &&
                it.startedAt == null
        }
            .forEach { jobs[it.id!!] = it.copy(startedAt = started.startedAt) }
        return started.attemptCount
    }

    @Synchronized
    override fun complete(id: Long, attempt: Int, now: Instant): Int = update(id, { it.isRunningAttempt(attempt) }) {
        it.copy(status = JobStatus.DONE, statusChangedAt = now, completedAt = now)
    }

    @Synchronized
    override fun requeue(id: Long, attempt: Int, errorCode: String, errorDetail: String?, now: Instant): Int =
        update(id, { it.isRunningAttempt(attempt) }) {
            it.copy(
                status = JobStatus.QUEUED,
                lastErrorCode = errorCode,
                lastErrorDetail = errorDetail,
                statusChangedAt = now,
                completedAt = null,
            )
        }

    @Synchronized
    override fun fail(id: Long, attempt: Int, errorCode: String, errorDetail: String?, now: Instant): Int =
        update(id, { it.isRunningAttempt(attempt) }) {
            it.copy(
                status = JobStatus.FAILED,
                lastErrorCode = errorCode,
                lastErrorDetail = errorDetail,
                statusChangedAt = now,
                completedAt = now,
            )
        }

    @Synchronized
    override fun failUnfinished(id: Long, errorCode: String, errorDetail: String?, now: Instant): Int {
        beforeFailUnfinished?.invoke(id, now)
        return update(id, { it.status.isActive }) {
            it.copy(
                status = JobStatus.FAILED,
                lastErrorCode = errorCode,
                lastErrorDetail = errorDetail,
                statusChangedAt = now,
                completedAt = now,
            )
        }
    }

    @Synchronized
    override fun findStale(queuedBefore: Instant, runningBefore: Instant, limit: Int): List<ProcessingJob> = jobs.values
        .filter {
            (it.status in WAITING && !it.isWaitingForTurn() && it.statusChangedAt.isBefore(queuedBefore)) ||
                (it.status == JobStatus.RUNNING && it.statusChangedAt.isBefore(runningBefore))
        }
        .sortedBy { it.statusChangedAt }
        .take(limit)

    @Synchronized
    override fun markRepublished(id: Long, queuedBefore: Instant, now: Instant): Int =
        update(id, { it.status in WAITING && it.statusChangedAt.isBefore(queuedBefore) }) {
            it.copy(status = JobStatus.QUEUED, statusChangedAt = now)
        }

    @Synchronized
    override fun findLatestAnalyzeCreatedAt(savedItemIds: Collection<Long>): Map<Long, Instant> = jobs.values
        .filter {
            it.savedItemId in savedItemIds &&
                ((it.jobType == JobType.ANALYZE && it.reason !in NOT_REQUESTED) || isResumedEmbed(it))
        }
        .groupBy { it.savedItemId }
        .mapValues { (_, jobs) -> jobs.maxOf { it.createdAt } }

    /** 다시 동의해 벡터 작업만 다시 넣은 것인가. 바로 앞의 처음 정리 · 다시 정리 작업이 정리가 아니라 벡터 작업이다. */
    private fun isResumedEmbed(job: ProcessingJob): Boolean = job.jobType == JobType.EMBED &&
        job.reason.isProcessing &&
        jobs.values.filter { it.savedItemId == job.savedItemId && it.reason.isProcessing && it.id!! < job.id!! }
            .maxByOrNull { it.id!! }?.jobType == JobType.EMBED

    @Synchronized
    override fun findActive(savedItemId: Long): List<ProcessingJob> =
        jobs.values.filter { it.savedItemId == savedItemId && it.status.isActive }.sortedBy { it.id }

    /** 지운 저장물인지는 몰라 그 작업도 준다. 부르는 쪽이 저장물을 읽으며 뺀다. */
    @Synchronized
    override fun findUnsettledByMember(memberId: Long): List<ProcessingJob> = jobs.values.filter { job ->
        memberOf(job.savedItemId) == memberId &&
            (
                job.status.isActive ||
                    (job.jobType == JobType.ANALYZE && job.status == JobStatus.FAILED && job.reason.isAutoClassify) &&
                    jobs.values.none {
                        it.savedItemId == job.savedItemId && it.jobType == JobType.ANALYZE && it.id!! > job.id!!
                    }
                )
    }

    @Synchronized
    override fun findSavedItemIdsWithActiveProcessing(
        startedUntil: Instant,
        requestedUntil: Instant,
        limit: Int,
    ): List<Long> = jobs.values
        .filter {
            it.status.isActive &&
                (it.jobType == JobType.EMBED || it.reason.isProcessing)
        }
        .filter {
            val startedAt = (if (it.reason.isProcessing) null else handedOverAnalyze(it))?.countedFrom ?: it.countedFrom
            if (startedAt != null) !startedAt.isAfter(startedUntil) else !it.createdAt.isAfter(requestedUntil)
        }
        .sortedBy { it.createdAt }
        .map { it.savedItemId }
        .distinct()
        .take(limit)

    @Synchronized
    override fun findLatestProcessing(savedItemId: Long): ProcessingJob? =
        jobs.values.filter { it.savedItemId == savedItemId && it.reason.isProcessing }.maxByOrNull { it.id!! }

    /** 메모 변경 · 재분류의 벡터 작업이 이어받은 정리 작업. 그 정리 뒤, 이 작업을 만들기 전에 끝난 벡터 작업이 있으면 이어받은 것이 아니다. */
    private fun handedOverAnalyze(job: ProcessingJob): ProcessingJob? {
        val ofItem = jobs.values.filter { it.savedItemId == job.savedItemId }
        val analyze = ofItem.filter { it.jobType == JobType.ANALYZE }.maxByOrNull { it.id!! }
            ?.takeIf { it.reason.isProcessing && it.status == JobStatus.DONE } ?: return null
        val alreadyFinished = ofItem.any {
            val completedAt = it.completedAt
            it.jobType == JobType.EMBED &&
                completedAt != null &&
                completedAt in analyze.completedAt!!..job.createdAt
        }
        return analyze.takeUnless { alreadyFinished }
    }

    @Synchronized
    override fun existsActiveAnalyze(savedItemId: Long): Boolean =
        jobs.values.any { it.savedItemId == savedItemId && it.jobType == JobType.ANALYZE && it.status.isActive }

    @Synchronized
    override fun existsActiveEmbed(savedItemId: Long): Boolean =
        jobs.values.any { it.savedItemId == savedItemId && it.jobType == JobType.EMBED && it.status.isActive }

    @Synchronized
    override fun findWithActiveEmbed(savedItemIds: Collection<Long>): Set<Long> =
        savedItemIds.filter { existsActiveEmbed(it) }.toSet()

    @Synchronized
    override fun findActiveReclassify(savedItemIds: Collection<Long>): List<ProcessingJob> = jobs.values.filter {
        it.savedItemId in savedItemIds &&
            it.jobType == JobType.ANALYZE &&
            it.reason.isAutoClassify &&
            it.status.isActive
    }

    @Synchronized
    override fun findActiveRetry(savedItemIds: Collection<Long>): List<ProcessingJob> = jobs.values.filter {
        it.savedItemId in savedItemIds && it.reason == JobReason.RETRY && it.status.isActive
    }

    @Synchronized
    override fun findLatestAnalyze(savedItemId: Long): ProcessingJob? = jobs.values.filter {
        it.savedItemId == savedItemId && it.jobType == JobType.ANALYZE
    }.maxByOrNull { it.id!! }.also { afterFindLatestAnalyze?.invoke(savedItemId) }

    @Synchronized
    override fun findProcessingAnalyzeBefore(savedItemId: Long, jobId: Long): ProcessingJob? = jobs.values.filter {
        it.savedItemId == savedItemId && it.jobType == JobType.ANALYZE && it.reason.isProcessing && it.id!! < jobId
    }.maxByOrNull { it.id!! }

    @Synchronized
    override fun findEmbeds(savedItemId: Long): List<ProcessingJob> = jobs.values
        .filter { it.savedItemId == savedItemId && it.jobType == JobType.EMBED }
        .sortedByDescending { it.id }

    @Synchronized
    override fun existsMemoWrittenResult(savedItemId: Long): Boolean =
        jobs.values.any { it.savedItemId == savedItemId && it.isMemoWritten() && it.status == JobStatus.DONE }

    @Synchronized
    override fun countMemoWrittenSince(memberIds: Collection<Long>, since: Instant): Long =
        findMemoWrittenSince(memberIds, since).count { it.status == JobStatus.DONE }.toLong()

    @Synchronized
    override fun findMemoWrittenSince(memberIds: Collection<Long>, since: Instant): List<ProcessingJob> =
        jobs.values.filter {
            it.isMemoWritten() &&
                (it.status == JobStatus.DONE || it.status.isActive) &&
                !it.createdAt.isBefore(since) &&
                memberOf(it.savedItemId) in memberIds
        }

    @Synchronized
    override fun countRetrySince(memberIds: Collection<Long>, since: Instant): Long {
        val (grouped, singles) = jobs.values.filter {
            it.jobType == JobType.ANALYZE &&
                it.reason == JobReason.RETRY &&
                !it.createdAt.isBefore(since) &&
                memberOf(it.savedItemId) in memberIds
        }.partition { it.groupId != null }
        return (singles.size + grouped.map { it.createdAt }.distinct().size).toLong()
    }

    @Synchronized
    override fun findLatestLlmLimitFailedAt(savedItemIds: Collection<Long>): Map<Long, Instant> = jobs.values
        .filter {
            it.savedItemId in savedItemIds &&
                it.status == JobStatus.FAILED &&
                it.lastErrorCode == LlmError.LLM_LIMIT_EXCEEDED.name &&
                !(it.jobType == JobType.ANALYZE && it.reason.isAutoClassify)
        }
        .groupBy { it.savedItemId }
        .mapValues { (_, jobs) -> jobs.maxOf { checkNotNull(it.completedAt) { "실패한 작업은 끝난 시각이 있다" } } }

    @Synchronized
    override fun purge(savedItemIds: Collection<Long>): Int {
        val ids = jobs.values.filter { it.savedItemId in savedItemIds }.map { it.id!! }
        ids.forEach(jobs::remove)
        return ids.size
    }

    private fun ProcessingJob.isMemoWritten() = jobType == JobType.ANALYZE && reason == JobReason.MEMO_WRITTEN

    private fun ProcessingJob.isRunningAttempt(attempt: Int) = status == JobStatus.RUNNING && attemptCount == attempt

    private fun update(id: Long, condition: (ProcessingJob) -> Boolean, change: (ProcessingJob) -> ProcessingJob): Int {
        val job = jobs[id] ?: return 0
        if (!condition(job)) return 0
        jobs[id] = change(job)
        return 1
    }

    companion object {
        private val WAITING = setOf(JobStatus.PENDING, JobStatus.QUEUED)

        /** 사용자가 정리를 요청한 것이 아닌 정리 작업의 사유. */
        private val NOT_REQUESTED = setOf(JobReason.MEMO_CLASSIFY, JobReason.MEMO_WRITTEN, JobReason.AUTO_RETRY)
    }
}
