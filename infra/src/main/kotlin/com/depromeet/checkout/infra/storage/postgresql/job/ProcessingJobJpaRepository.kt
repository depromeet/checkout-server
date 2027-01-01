package com.depromeet.checkout.infra.storage.postgresql.job

import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobStatus
import com.depromeet.checkout.core.job.JobType
import org.springframework.data.domain.Limit
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant

/**
 * 처리 작업의 생성과 상태 전이. 전이 번호는 설계 문서의 "SQS 처리 작업 규칙" 표를 따른다.
 * 모든 UPDATE 에 지금 상태 조건을 붙여, 늦은 갱신이나 중복 메시지가 상태를 덮지 않게 한다.
 */
interface ProcessingJobJpaRepository : JpaRepository<ProcessingJobJpaEntity, Long> {
    /**
     * 전이 1. 부분 유일 인덱스에 걸리면 삽입하지 않고 null. 진행 중(PENDING·QUEUED·RUNNING)인 ANALYZE 작업이 있으면
     * uk_processing_job_active_analyze, 대기 중(PENDING·QUEUED)인 EMBED 작업이 있으면 uk_processing_job_pending_embed 에 걸린다.
     * 두 부분 인덱스를 한 ON CONFLICT 대상으로 적을 수 없어 대상을 적지 않는다. 이 테이블의 유일 제약은 PK 와 이 둘뿐이다.
     */
    @Query(
        value = """
            insert into processing_job (saved_item_id, job_type, reason, status, attempt_count, status_changed_at, created_at,
                started_at, group_id)
            values (:savedItemId, :jobType, :reason, 'PENDING', 0, :now, :now, cast(:startedAt as timestamptz), cast(:groupId as bigint))
            on conflict do nothing
            returning id
        """,
        nativeQuery = true,
    )
    fun insertIfNoDuplicate(
        @Param("savedItemId") savedItemId: Long,
        @Param("jobType") jobType: String,
        @Param("reason") reason: String,
        @Param("now") now: Instant,
        @Param("startedAt") startedAt: Instant?,
        @Param("groupId") groupId: Long?,
    ): Long?

    /** 전이 2 */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        """
        update ProcessingJobJpaEntity j set j.status = 'QUEUED', j.statusChangedAt = :now
        where j.id = :id and j.status = 'PENDING'
        """,
    )
    fun markQueued(@Param("id") id: Long, @Param("now") now: Instant): Int

    /** 함께 처리할 작업들에 묶음 번호를 남긴다. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update ProcessingJobJpaEntity j set j.groupId = :groupId where j.id in :ids")
    fun assignGroup(@Param("ids") ids: Collection<Long>, @Param("groupId") groupId: Long): Int

    /**
     * 전이 3. 올린 시도 횟수를 돌려준다. 가져가지 못하면 null.
     * 시작 시각은 처음 한 번만 남긴다. 앞 버전의 앱이 실행한 적이 있으면 만든 때로 채운다([com.depromeet.checkout.core.job.ProcessingJob.countedFrom]).
     *
     * 묶음의 작업이면 아직 시작하지 않은 같은 묶음의 작업에도 그 시각을 남긴다. 같은 묶음의 둘이 동시에 시작하면 서로의 행을 기다리게 되므로
     * 잠긴 행은 건너뛴다. 건너뛴 행은 잠근 쪽이 제 시각을 남긴다.
     */
    @Query(
        value = """
            with started as (
                update processing_job
                set status = 'RUNNING', attempt_count = attempt_count + 1, status_changed_at = :now,
                    started_at = coalesce(started_at, case when attempt_count > 0 then created_at else :now end)
                where id = :id
                  and (status in ('PENDING', 'QUEUED') or (status = 'RUNNING' and status_changed_at < :staleBefore))
                returning id, attempt_count, started_at, group_id
            ), waiting as (
                select w.id, s.started_at from processing_job w
                join started s on s.group_id = w.group_id and s.id <> w.id
                where w.status in ('PENDING', 'QUEUED', 'RUNNING') and w.started_at is null
                for update of w skip locked
            ), counted as (
                update processing_job j set started_at = waiting.started_at from waiting where j.id = waiting.id
            )
            select attempt_count from started
        """,
        nativeQuery = true,
    )
    fun start(@Param("id") id: Long, @Param("staleBefore") staleBefore: Instant, @Param("now") now: Instant): Int?

    /** 전이 4 */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        """
        update ProcessingJobJpaEntity j set j.status = 'DONE', j.statusChangedAt = :now, j.completedAt = :now
        where j.id = :id and j.status = 'RUNNING' and j.attemptCount = :attempt
        """,
    )
    fun complete(@Param("id") id: Long, @Param("attempt") attempt: Int, @Param("now") now: Instant): Int

    /** 전이 5(QUEUED), 6(FAILED). 차례 번호가 맞는 RUNNING 작업만. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        """
        update ProcessingJobJpaEntity j set
            j.status = :status, j.lastErrorCode = :errorCode, j.lastErrorDetail = :errorDetail,
            j.statusChangedAt = :now, j.completedAt = :completedAt
        where j.id = :id and j.status = 'RUNNING' and j.attemptCount = :attempt
        """,
    )
    fun finishAttemptWithError(
        @Param("id") id: Long,
        @Param("attempt") attempt: Int,
        @Param("status") status: JobStatus,
        @Param("errorCode") errorCode: String,
        @Param("errorDetail") errorDetail: String?,
        @Param("completedAt") completedAt: Instant?,
        @Param("now") now: Instant,
    ): Int

    /** 전이 7 */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        """
        update ProcessingJobJpaEntity j set
            j.status = 'FAILED', j.lastErrorCode = :errorCode, j.lastErrorDetail = :errorDetail,
            j.statusChangedAt = :now, j.completedAt = :now
        where j.id = :id and j.status not in ('DONE', 'FAILED')
        """,
    )
    fun failUnfinished(
        @Param("id") id: Long,
        @Param("errorCode") errorCode: String,
        @Param("errorDetail") errorDetail: String?,
        @Param("now") now: Instant,
    ): Int

    /** 전이 8. 차례를 기다리는 작업(`ProcessingJob.waitsForTurn`)은 발행한 뒤부터 본다. */
    @Query(
        """
        select j from ProcessingJobJpaEntity j
        where (j.status in ('PENDING', 'QUEUED') and j.statusChangedAt < :queuedBefore
                and not (j.status = 'PENDING' and j.jobType = 'ANALYZE' and (j.groupId is not null or j.reason = 'AUTO_RETRY')))
           or (j.status = 'RUNNING' and j.statusChangedAt < :runningBefore)
        order by j.statusChangedAt
        """,
    )
    fun findStale(
        @Param("queuedBefore") queuedBefore: Instant,
        @Param("runningBefore") runningBefore: Instant,
        limit: Limit,
    ): List<ProcessingJobJpaEntity>

    /** 전이 8. 아직 오래 대기 중인 작업만. 동시에 부르면 행 잠금 뒤 조건을 다시 보므로 하나만 갱신한다. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        """
        update ProcessingJobJpaEntity j set j.status = 'QUEUED', j.statusChangedAt = :now
        where j.id = :id and j.status in ('PENDING', 'QUEUED') and j.statusChangedAt < :queuedBefore
        """,
    )
    fun markRepublished(
        @Param("id") id: Long,
        @Param("queuedBefore") queuedBefore: Instant,
        @Param("now") now: Instant,
    ): Int

    // 아래 셋은 1초마다 부른다. 진행 중인 작업만 담는 idx_processing_job_unfinished 를 탄다.

    /** 하나씩 요청해 발행했고 아직 시작하지 않은 작업이 있는가. */
    @Query(
        """
        select count(j) > 0 from ProcessingJobJpaEntity j
        where j.status in ('PENDING', 'QUEUED') and j.groupId is null and j.reason <> 'AUTO_RETRY'
          and j.attemptCount = 0 and j.statusChangedAt >= :since
        """,
    )
    fun existsWaitingSingle(@Param("since") since: Instant): Boolean

    /** 차례를 기다리던 작업 중 발행했고 끝나지 않은 것. 벡터 작업은 바로 발행하므로 PENDING 도 센다. */
    @Query(
        """
        select count(j) from ProcessingJobJpaEntity j
        where j.status in ('PENDING', 'QUEUED', 'RUNNING') and (j.groupId is not null or j.reason = 'AUTO_RETRY')
          and not (j.status = 'PENDING' and j.jobType = 'ANALYZE')
        """,
    )
    fun countInFlightAfterWaiting(): Long

    /** 처리하던 묶음은 하나라도 발행했거나 시작한 묶음이다. 없으면 번호가 가장 작은 묶음을 고른다. */
    @Query(
        value = """
            with current_group as (
                select group_id from processing_job
                where status in ('PENDING', 'QUEUED', 'RUNNING') and group_id is not null
                group by group_id
                order by bool_and(status = 'PENDING' and job_type = 'ANALYZE' and started_at is null), group_id
                limit 1
            )
            select j.* from processing_job j
            where j.status = 'PENDING' and j.job_type = 'ANALYZE'
              and (
                j.group_id = (select group_id from current_group)
                or (j.group_id is null and j.reason = 'AUTO_RETRY' and j.created_at <= :now)
              )
            order by j.group_id is null, case when j.group_id is null then j.created_at end, j.id
            limit :limit
        """,
        nativeQuery = true,
    )
    fun findNextWaiting(@Param("now") now: Instant, @Param("limit") limit: Int): List<ProcessingJobJpaEntity>

    /** 자동으로 한 번 더 정리하기로 한 적이 있는 저장물. idx_processing_job_saved_item 을 탄다. */
    @Query(
        """
        select distinct j.savedItemId from ProcessingJobJpaEntity j
        where j.savedItemId in :savedItemIds and j.reason = 'AUTO_RETRY'
        """,
    )
    fun findAutoRetried(@Param("savedItemIds") savedItemIds: Collection<Long>): List<Long>

    /**
     * 저장물마다 가장 최근 정리 작업의 생성 시각. 메모 자동 분류와 자동으로 한 번 더 정리하는 작업은 사용자의 정리 요청이 아니라 세지 않는다.
     * 다시 동의해 벡터 작업만 다시 넣었으면 그 벡터 작업도 센다. 바로 앞의 처음 정리 · 다시 정리 작업이 벡터 작업인 것이 그것이다.
     * idx_processing_job_saved_item(saved_item_id, created_at desc)을 탄다.
     */
    @Query(
        """
        select j.savedItemId as savedItemId, max(j.createdAt) as createdAt from ProcessingJobJpaEntity j
        where j.savedItemId in :savedItemIds and (
            (j.jobType = 'ANALYZE' and j.reason not in ('MEMO_CLASSIFY', 'MEMO_WRITTEN', 'AUTO_RETRY'))
            or (j.jobType = 'EMBED' and j.reason in ('INITIAL', 'RETRY', 'AUTO_RETRY') and exists (
                select 1 from ProcessingJobJpaEntity p
                where p.jobType = 'EMBED' and p.id = (
                    select max(q.id) from ProcessingJobJpaEntity q
                    where q.savedItemId = j.savedItemId and q.reason in ('INITIAL', 'RETRY', 'AUTO_RETRY') and q.id < j.id
                )
            ))
        )
        group by j.savedItemId
        """,
    )
    fun findLatestAnalyzeCreatedAt(@Param("savedItemIds") savedItemIds: Collection<Long>): List<LatestJobCreatedAt>

    /** 저장물의 진행 중인 작업. idx_processing_job_saved_item 으로 저장물을 좁힌다. */
    fun findBySavedItemIdAndStatusInOrderById(
        savedItemId: Long,
        statuses: Collection<JobStatus>,
    ): List<ProcessingJobJpaEntity>

    /**
     * 정리 마감 후보. 시작한 지 5분([startedUntil])이나 시작하지 못하고 1시간([requestedUntil])이 된 진행 중인 처음 정리 · 다시 정리 · 벡터 작업이 있는
     * 저장물을 먼저 만든 작업 순서로. 시작 시각은 `ProcessingJob.countedFrom` 과 같다.
     *
     * 메모 변경 · 재분류의 벡터 작업은, 가장 최근 정리 작업이 끝난 처음 정리 · 다시 정리이고 그 뒤 이 작업을 만들기 전에 끝난 벡터 작업이 없으면
     * (정리를 이어받음) 그 정리 작업의 시작 시각으로 잰다. 먼저 끝난 벡터 작업이 있으면 이어받은 것으로 보지 않고 제 시각으로 잰다.
     *
     * 마지막 규칙은 `RetryProgress.request` 와 일부러 다르다. 다시 정리의 벡터가 실패한 뒤 메모를 고친 저장물을 다시 정리의 시각으로
     * 재면, 예약 작업이 실패 원인을 바로 일시적 오류로 바꾼다.
     * 한계: 저장 없이 끝난(stale) 벡터 작업도 먼저 끝난 것으로 센다. 다시 정리 중 메모를 두 번 고치거나, 다시 정리 전에 만든 메모 벡터 작업이
     * 정리 뒤에 끝나고 메모를 고치면 후보에 늦게 든다. 그 벡터 작업이 끝나면 `EmbedJobHandler.retryOverDeadline` 이 마무리한다.
     * 실패한 것만 세면 이미 정리 완료된 저장물의 벡터 작업이 한 번에 100개인 후보 자리를 차지해 이렇게 두었다.
     *
     * 진행 중인 작업만 담는 idx_processing_job_unfinished 로 고르고, 정리 작업은 idx_processing_job_saved_item 으로 찾는다.
     */
    @Query(
        value = """
            select c.saved_item_id from (
                select j.saved_item_id, j.created_at, coalesce(
                    case when j.job_type = 'EMBED' and j.reason not in ('INITIAL', 'RETRY', 'AUTO_RETRY') then
                        (select coalesce(a.started_at, a.created_at) from processing_job a
                         where a.id = (
                             select max(l.id) from processing_job l
                             where l.saved_item_id = j.saved_item_id and l.job_type = 'ANALYZE'
                         )
                           and a.reason in ('INITIAL', 'RETRY', 'AUTO_RETRY') and a.status = 'DONE'
                           and not exists (
                               select 1 from processing_job e
                               where e.saved_item_id = j.saved_item_id and e.job_type = 'EMBED'
                                 and e.completed_at between a.completed_at and j.created_at
                           ))
                    end,
                    j.started_at,
                    case when j.attempt_count > 0 then j.created_at end
                ) as started_at
                from processing_job j
                where j.status in ('PENDING', 'QUEUED', 'RUNNING')
                  and (j.job_type = 'EMBED' or j.reason in ('INITIAL', 'RETRY', 'AUTO_RETRY'))
            ) c
            where c.started_at <= :startedUntil or (c.started_at is null and c.created_at <= :requestedUntil)
            group by c.saved_item_id
            order by min(c.created_at), c.saved_item_id
            limit :limit
        """,
        nativeQuery = true,
    )
    fun findSavedItemIdsWithActiveProcessing(
        @Param("startedUntil") startedUntil: Instant,
        @Param("requestedUntil") requestedUntil: Instant,
        @Param("limit") limit: Int,
    ): List<Long>

    /** 저장물의 가장 나중에 만든 [reasons] 사유의 작업. idx_processing_job_saved_item 으로 저장물을 좁힌다. */
    fun findFirstBySavedItemIdAndReasonInOrderByIdDesc(
        savedItemId: Long,
        reasons: Collection<JobReason>,
    ): ProcessingJobJpaEntity?

    /** 진행 중인 정리 작업이 있는가. uk_processing_job_active_analyze 를 탄다. */
    @Query(
        """
        select count(j) > 0 from ProcessingJobJpaEntity j
        where j.savedItemId = :savedItemId and j.jobType = 'ANALYZE' and j.status in ('PENDING', 'QUEUED', 'RUNNING')
        """,
    )
    fun existsActiveAnalyze(@Param("savedItemId") savedItemId: Long): Boolean

    /** 진행 중인 벡터 작업이 있는지. idx_processing_job_saved_item 으로 저장물을 좁힌다. */
    @Query(
        """
        select count(j) > 0 from ProcessingJobJpaEntity j
        where j.savedItemId = :savedItemId and j.jobType = 'EMBED' and j.status in ('PENDING', 'QUEUED', 'RUNNING')
        """,
    )
    fun existsActiveEmbed(@Param("savedItemId") savedItemId: Long): Boolean

    /** [savedItemIds] 중 진행 중인 벡터 작업이 있는 것. */
    @Query(
        """
        select distinct j.savedItemId from ProcessingJobJpaEntity j
        where j.savedItemId in :savedItemIds and j.jobType = 'EMBED' and j.status in ('PENDING', 'QUEUED', 'RUNNING')
        """,
    )
    fun findWithActiveEmbed(@Param("savedItemIds") savedItemIds: Collection<Long>): List<Long>

    /**
     * 저장물의 가장 나중에 만든 작업 하나. 생성 시각은 요청을 받은 시각이라 먼저 받은 요청이 늦게 넣은 작업이 더 이를 수 있어 ID 로 고른다.
     * idx_processing_job_saved_item(saved_item_id, created_at desc) 으로 저장물을 좁힌다.
     */
    fun findFirstBySavedItemIdAndJobTypeOrderByIdDesc(savedItemId: Long, jobType: JobType): ProcessingJobJpaEntity?

    /** 저장물마다 가장 나중에 만든 정리 작업. idx_processing_job_saved_item 을 탄다. */
    @Query(
        """
        select j from ProcessingJobJpaEntity j where j.id in (
            select max(l.id) from ProcessingJobJpaEntity l
            where l.savedItemId in :savedItemIds and l.jobType = 'ANALYZE' group by l.savedItemId
        )
        """,
    )
    fun findLatestAnalyzes(@Param("savedItemIds") savedItemIds: Collection<Long>): List<ProcessingJobJpaEntity>

    /** 저장물의 [id] 보다 먼저 만든 작업 중 가장 나중 것. idx_processing_job_saved_item 으로 저장물을 좁힌다. */
    fun findFirstBySavedItemIdAndJobTypeAndReasonInAndIdLessThanOrderByIdDesc(
        savedItemId: Long,
        jobType: JobType,
        reasons: Collection<JobReason>,
        id: Long,
    ): ProcessingJobJpaEntity?

    /** 저장물의 작업을 나중에 만든 것부터. idx_processing_job_saved_item 으로 저장물을 좁힌다. */
    fun findBySavedItemIdAndJobTypeOrderByIdDesc(savedItemId: Long, jobType: JobType): List<ProcessingJobJpaEntity>

    /** 진행 중인 자동 분류 작업(재분류 · 메모 자동 분류). uk_processing_job_active_analyze 를 탄다. */
    @Query(
        """
        select j from ProcessingJobJpaEntity j
        where j.savedItemId in :savedItemIds and j.jobType = 'ANALYZE'
          and j.reason in ('CATEGORY_CHANGED', 'MEMO_CLASSIFY', 'MEMO_WRITTEN')
          and j.status in ('PENDING', 'QUEUED', 'RUNNING')
        """,
    )
    fun findActiveReclassify(@Param("savedItemIds") savedItemIds: Collection<Long>): List<ProcessingJobJpaEntity>

    /**
     * 회원의 지우지 않은 저장물에 진행 중인 작업과, 가장 최근 정리 작업이 실패한 자동 분류인 것. 회원의 저장물(idx_saved_item_member_created)에서
     * 저장물의 작업(idx_processing_job_saved_item)으로 간다.
     */
    @Query(
        value = """
            select j.* from processing_job j
            join saved_item i on i.id = j.saved_item_id
            where i.member_id = :memberId and i.deleted_at is null
              and (
                j.status in ('PENDING', 'QUEUED', 'RUNNING')
                or (
                  j.status = 'FAILED' and j.job_type = 'ANALYZE'
                  and j.reason in ('CATEGORY_CHANGED', 'MEMO_CLASSIFY', 'MEMO_WRITTEN')
                  and not exists (
                    select 1 from processing_job later
                    where later.saved_item_id = j.saved_item_id and later.job_type = 'ANALYZE' and later.id > j.id
                  )
                )
              )
        """,
        nativeQuery = true,
    )
    fun findUnsettledByMember(@Param("memberId") memberId: Long): List<ProcessingJobJpaEntity>

    /** 진행 중인 다시 정리 작업(정리 · 벡터). idx_processing_job_saved_item 으로 저장물을 좁힌다. */
    @Query(
        """
        select j from ProcessingJobJpaEntity j
        where j.savedItemId in :savedItemIds and j.reason = 'RETRY' and j.status in ('PENDING', 'QUEUED', 'RUNNING')
        """,
    )
    fun findActiveRetry(@Param("savedItemIds") savedItemIds: Collection<Long>): List<ProcessingJobJpaEntity>

    /** 메모를 써서 시작한 분류가 결과를 낸 작업이 있는가. idx_processing_job_saved_item 으로 저장물을 좁힌다. */
    @Query(
        """
        select count(j) > 0 from ProcessingJobJpaEntity j
        where j.savedItemId = :savedItemId and j.jobType = 'ANALYZE' and j.reason = 'MEMO_WRITTEN' and j.status = 'DONE'
        """,
    )
    fun existsMemoWrittenResult(@Param("savedItemId") savedItemId: Long): Boolean

    /**
     * 회원들이 메모를 써서 시작한 분류 수. 회원의 저장물(idx_saved_item_member_created_all)에서 저장물의 작업(idx_processing_job_saved_item)으로 간다.
     * 지운 저장물도 센다.
     */
    @Query(
        value = """
            select count(*) from processing_job j
            join saved_item i on i.id = j.saved_item_id
            where i.member_id in (:memberIds) and j.job_type = 'ANALYZE' and j.reason = 'MEMO_WRITTEN'
              and j.status = 'DONE' and j.created_at >= :since
        """,
        nativeQuery = true,
    )
    fun countMemoWrittenSince(@Param("memberIds") memberIds: Collection<Long>, @Param("since") since: Instant): Long

    /** 회원들이 메모를 써서 시작한 분류 중 결과가 나온 것과 진행 중인 것. [countMemoWrittenSince] 와 같은 길로 간다. */
    @Query(
        value = """
            select j.* from processing_job j
            join saved_item i on i.id = j.saved_item_id
            where i.member_id in (:memberIds) and j.job_type = 'ANALYZE' and j.reason = 'MEMO_WRITTEN'
              and j.status in ('PENDING', 'QUEUED', 'RUNNING', 'DONE') and j.created_at >= :since
        """,
        nativeQuery = true,
    )
    fun findMemoWrittenSince(
        @Param("memberIds") memberIds: Collection<Long>,
        @Param("since") since: Instant,
    ): List<ProcessingJobJpaEntity>

    /**
     * 회원들의 다시 정리 요청 수. [countMemoWrittenSince] 와 같은 길로 간다. 지운 저장물도 센다.
     * 모두 다시 정리는 요청 하나가 만든 작업의 생성 시각이 같아 시각마다 한 번으로 센다.
     */
    @Query(
        value = """
            select count(*) filter (where j.group_id is null)
                + count(distinct j.created_at) filter (where j.group_id is not null)
            from processing_job j
            join saved_item i on i.id = j.saved_item_id
            where i.member_id in (:memberIds) and j.job_type = 'ANALYZE' and j.reason = 'RETRY'
              and j.created_at >= :since
        """,
        nativeQuery = true,
    )
    fun countRetrySince(@Param("memberIds") memberIds: Collection<Long>, @Param("since") since: Instant): Long

    /** 저장물마다 마지막으로 [errorCode] 로 실패한 작업이 끝난 시각. 자동 분류 정리 작업은 뺀다. idx_processing_job_saved_item 을 탄다. */
    @Query(
        """
        select j.savedItemId as savedItemId, max(j.completedAt) as completedAt from ProcessingJobJpaEntity j
        where j.savedItemId in :savedItemIds and j.status = 'FAILED' and j.lastErrorCode = :errorCode
          and not (j.jobType = 'ANALYZE' and j.reason in ('CATEGORY_CHANGED', 'MEMO_CLASSIFY', 'MEMO_WRITTEN'))
        group by j.savedItemId
        """,
    )
    fun findLatestLlmLimitFailedAt(
        @Param("savedItemIds") savedItemIds: Collection<Long>,
        @Param("errorCode") errorCode: String,
    ): List<LatestJobCompletedAt>

    /** 저장물들의 작업을 상태와 상관없이 지운다. idx_processing_job_saved_item 을 탄다. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from ProcessingJobJpaEntity j where j.savedItemId in :savedItemIds")
    fun deleteBySavedItemIds(@Param("savedItemIds") savedItemIds: Collection<Long>): Int
}

/** 저장물별 가장 최근 작업 생성 시각(조회 결과 모양). */
interface LatestJobCreatedAt {
    val savedItemId: Long
    val createdAt: Instant
}

/** 저장물별 마지막 작업이 끝난 시각(조회 결과 모양). */
interface LatestJobCompletedAt {
    val savedItemId: Long
    val completedAt: Instant
}
