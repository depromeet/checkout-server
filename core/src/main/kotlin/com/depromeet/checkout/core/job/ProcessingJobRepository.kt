package com.depromeet.checkout.core.job

import java.time.Instant

/**
 * 처리 작업 저장소. 상태를 바꾸는 메서드는 WHERE 조건을 붙인 UPDATE 이고 갱신한 행 수를 돌려준다.
 * 0 이면 그 동작을 하지 않는다(이미 다른 쪽이 처리했거나 늦은 갱신이다).
 */
interface ProcessingJobRepository {
    /**
     * 전이 1(없음 → PENDING). 같은 저장물에 진행 중(PENDING·QUEUED·RUNNING)인 ANALYZE 작업, 또는 대기 중(PENDING·QUEUED)인
     * EMBED 작업이 있으면 만들지 않고 null 을 돌려준다(실패가 아니다). 동시에 요청해도 DB 유일 인덱스가 하나만 통과시킨다.
     * 실행 중(RUNNING)인 EMBED 작업이 있으면 새로 만든다. 임베딩 작업은 실행할 때 최신 저장물을 읽는다.
     */
    fun create(job: ProcessingJob): ProcessingJob?

    /**
     * 차례를 기다렸다가 함께 처리할 작업들을 만든다. 만든 것만 받은 순서로 돌려준다([create] 가 만들지 않는 것은 빠진다).
     * 묶음 번호([ProcessingJob.groupId])는 만든 첫 작업의 ID 라, 번호가 작은 묶음이 먼저 만든 묶음이다.
     */
    fun createGroup(jobs: List<ProcessingJob>): List<ProcessingJob>

    fun findById(id: Long): ProcessingJob?

    /** 전이 2(PENDING → QUEUED). 발행자가 메시지를 보낸 뒤 호출한다. */
    fun markQueued(id: Long, now: Instant): Int

    /**
     * 전이 3(PENDING·QUEUED → RUNNING). [staleBefore] 보다 오래 RUNNING 인 작업(가시성 제한 시간이 지난 것)도 다시 가져간다.
     * 시도 횟수를 1 올리고, 올린 값(이 워커의 차례 번호)을 돌려준다. 가져가지 못하면 null.
     * 처음 잡았으면 시작 시각([ProcessingJob.startedAt])을 남긴다. 이미 있으면(다시 시도, 정리에서 물려받은 벡터 작업) 그대로 둔다.
     * 묶음의 작업이면 아직 시작하지 않은 같은 묶음의 작업에도 그 시각을 남긴다. 5분은 묶음의 처리를 시작한 때부터 센다.
     */
    fun start(id: Long, staleBefore: Instant, now: Instant): Int?

    /**
     * 전이 4(RUNNING → DONE). [attempt] 가 차례 번호와 같을 때만.
     *
     * 결과 저장, EMBED 작업 생성, 저장물 화면 상태(DONE)와 한 트랜잭션으로 묶어야 한다. 저장소 메서드는 각자 커밋하므로
     * 외부 호출(수집·LLM)이 끝난 뒤 이 저장들만 하는 별도 서비스 메서드에 `@Transactional` 을 붙여 묶는다.
     */
    fun complete(id: Long, attempt: Int, now: Instant): Int

    /** 전이 5(RUNNING → QUEUED). 재시도할 수 있는 실패. 메시지를 지우지 않아 재시도 대기 뒤 SQS 가 다시 보낸다. */
    fun requeue(id: Long, attempt: Int, errorCode: String, errorDetail: String?, now: Instant): Int

    /** 전이 6(RUNNING → FAILED). 재시도할 수 없는 실패이거나 시도 횟수 상한에 닿았다. */
    fun fail(id: Long, attempt: Int, errorCode: String, errorDetail: String?, now: Instant): Int

    /** 전이 7(끝나지 않은 작업 → FAILED). API 요청이나 정리 마감이 남은 작업을 끝낼 때 쓴다. */
    fun failUnfinished(id: Long, errorCode: String, errorDetail: String?, now: Instant): Int

    /**
     * 전이 8(재발행 대상). [queuedBefore] 전부터 PENDING·QUEUED 그대로이거나, [runningBefore] 전부터 RUNNING 그대로인 작업.
     * 상태는 바꾸지 않는다. 오래된 순서로 [limit] 개까지. 차례를 기다리는 PENDING 작업([ProcessingJob.waitsForTurn])은 뺀다.
     */
    fun findStale(queuedBefore: Instant, runningBefore: Instant, limit: Int): List<ProcessingJob>

    /**
     * 전이 8(재발행). [queuedBefore] 전부터 PENDING·QUEUED 그대로인 작업을 QUEUED 로 두고 상태 바뀐 시각을 [now] 로 올린다.
     * 1 이면 이 호출이 재발행을 맡았다. 다른 스케줄러가 먼저 올렸거나 그사이 워커가 잡았으면 0 이다.
     * 시각을 올려 다음 주기의 [findStale] 에서 빠지고, 뒤에 있던 작업이 묶음에 들어온다.
     */
    fun markRepublished(id: Long, queuedBefore: Instant, now: Instant): Int

    // 아래 셋은 차례를 기다리는 작업([ProcessingJob.waitsForTurn])을 발행하는 예약 작업이 쓴다.

    /** 하나씩 요청한 작업 중 [since] 이후에 발행하고 아직 한 번도 시작하지 않은 것이 있는가. */
    fun existsWaitingSingle(since: Instant): Boolean

    /** 발행했고 아직 끝나지 않은, 차례를 기다리던 작업 수. 이어진 벡터 작업도 센다. */
    fun countInFlightAfterWaiting(): Int

    /**
     * 다음에 발행할 작업을 [limit] 개까지. 처리하던 묶음(없으면 가장 먼저 만든 묶음)의 PENDING 작업을 만든 순서로 주고, 남는 자리에
     * [now] 까지 때가 된 자동으로 한 번 더 정리하는 작업을 때가 된 순서로 준다. 처리하던 묶음에 끝나지 않은 작업이 있으면 다음 묶음은 주지 않는다.
     */
    fun findNextWaiting(now: Instant, limit: Int): List<ProcessingJob>

    /** [savedItemIds] 중 자동으로 한 번 더 정리하기로 한 적이 있는 것. 끝난 작업도 본다. */
    fun findAutoRetried(savedItemIds: Collection<Long>): Set<Long>

    /**
     * [savedItemIds] 마다 가장 최근에 만든 정리(ANALYZE) 작업의 생성 시각. 끝난 작업도 본다. 정리 작업이 없는 저장물은 빠진다.
     * 저장 · 다시 정리와, 정리 전(PENDING)으로 멈춘 저장물의 다시 동의 이어 가기 · 멈춘 저장물 이어 가기가 정리 작업을 만들므로, 정리를 마지막으로 요청하거나 이어 간 시각이다.
     * 처음 정리 · 다시 정리의 벡터 단계에서 철회로 건너뛰고 다시 동의해 벡터(EMBED) 작업만 다시 넣었으면 그 벡터 작업을 만든 시각이다(멈춘 정리가 이어진 시각).
     * 처음 정리 · 다시 정리의 벡터 작업 바로 앞의 처음 정리 · 다시 정리 작업이 정리가 아니라 벡터 작업이면 다시 넣은 것이다.
     * 정리에 바로 이어진 벡터 작업과 메모 변경 · 재분류의 벡터 작업(정리를 이어받아 철회 뒤 다시 넣은 것도)은 세지 않는다.
     * 메모 자동 분류([JobReason.isMemoClassify])와 자동으로 한 번 더 정리(`AUTO_RETRY`)하는 작업은 사용자의 정리 요청이 아니라 세지 않는다
     * (spec `be/api-import.md` 2절 `requestedAt`).
     */
    fun findLatestAnalyzeCreatedAt(savedItemIds: Collection<Long>): Map<Long, Instant>

    /**
     * 저장물의 가장 최근 정리(ANALYZE) 작업. 생성 시각이 아니라 가장 나중에 만든(넣은) 작업이다. 사유는 가리지 않고 끝난 작업도 본다.
     * 정리 작업이 없으면 null 이다.
     */
    fun findLatestAnalyze(savedItemId: Long): ProcessingJob?

    /** [savedItemIds] 마다 [findLatestAnalyze]. 정리 작업이 없는 저장물은 빠진다. */
    fun findLatestAnalyzes(savedItemIds: Collection<Long>): List<ProcessingJob>

    /**
     * [jobId] 보다 먼저 만든, 저장물의 가장 최근 처음 정리 · 다시 정리의 정리(ANALYZE) 작업. 끝난 작업도 본다. 재분류 · 메모 자동 분류는
     * 원문을 정리하는 작업이 아니라 보지 않는다. 없으면 null 이다.
     */
    fun findProcessingAnalyzeBefore(savedItemId: Long, jobId: Long): ProcessingJob?

    /** 저장물의 벡터(EMBED) 작업 전부를 나중에 만든 것부터. 사유는 가리지 않고 끝난 작업도 본다. */
    fun findEmbeds(savedItemId: Long): List<ProcessingJob>

    /** 저장물에 진행 중(PENDING·QUEUED·RUNNING)인 작업. 종류 · 사유는 가리지 않는다. */
    fun findActive(savedItemId: Long): List<ProcessingJob>

    /**
     * [memberId] 의 지우지 않은 저장물에서 진행 상태나 카테고리가 저장된 값과 다르게 보일 수 있는 작업(컬렉션 카드 · 현황).
     * 진행 중(PENDING·QUEUED·RUNNING)인 모든 작업과, 가장 최근 정리(ANALYZE) 작업이 실패한 자동 분류(재분류 · 메모 자동 분류)인 것이다.
     */
    fun findUnsettledByMember(memberId: Long): List<ProcessingJob>

    /**
     * 정리 마감 후보([com.depromeet.checkout.core.item.ProcessingDeadline]). [startedUntil] 까지(같은 시각 포함) 시작했거나,
     * 아직 시작하지 않고 [requestedUntil] 까지 만든 진행 중인 작업이 있는 저장물. 처음 정리 · 다시 정리 작업과 벡터 작업(사유를 가리지 않는다.
     * 다시 정리를 마무리하는 메모 벡터가 있다)만 본다. 먼저 만든 작업 순서로 [limit] 개까지.
     *
     * 시작 시각은 [ProcessingJob.countedFrom] 이다. 다만 끝난 처음 정리 · 다시 정리를 이어받은 메모 변경 · 재분류 벡터 작업은 그 정리 작업의 것이다.
     * 그 정리 뒤 먼저 끝난 벡터 작업이 있으면 이어받은 것으로 보지 않는다.
     */
    fun findSavedItemIdsWithActiveProcessing(startedUntil: Instant, requestedUntil: Instant, limit: Int): List<Long>

    /**
     * 저장물의 가장 나중에 만든 처음 정리 · 다시 정리 작업. 이어진 벡터(EMBED) 작업과 끝난 작업도 본다. 정리를 마지막으로 요청하거나 이어 간
     * 정리의 5분을 여기서 읽는다. 없으면 null 이다.
     */
    fun findLatestProcessing(savedItemId: Long): ProcessingJob?

    /** 저장물에 진행 중(PENDING·QUEUED·RUNNING)인 정리(ANALYZE) 작업이 있는가. 사유는 가리지 않는다. */
    fun existsActiveAnalyze(savedItemId: Long): Boolean

    /** 저장물에 진행 중(PENDING·QUEUED·RUNNING)인 벡터(EMBED) 작업이 있는가. 사유는 가리지 않는다. */
    fun existsActiveEmbed(savedItemId: Long): Boolean

    /** [savedItemIds] 중 [existsActiveEmbed] 인 것. */
    fun findWithActiveEmbed(savedItemIds: Collection<Long>): Set<Long>

    // 메모 자동 분류 작업은 ANALYZE 이고, 정리 실패 직후 서버가 시작하면 MEMO_CLASSIFY, 사용자가 메모를 써서(S-6) 시작하면 MEMO_WRITTEN 이다.
    // 화면의 분류 중은 둘과 앞 릴리스가 넣은 재분류(CATEGORY_CHANGED)를 함께 보고, 저장물마다 한 번 · 하루 한도는 MEMO_WRITTEN 만 센다.

    /**
     * [savedItemIds] 중 진행 중(PENDING·QUEUED·RUNNING)인 자동 분류 작업(재분류 · 메모 자동 분류). 저장물마다 많아야 하나다
     * (진행 중인 ANALYZE 는 하나).
     */
    fun findActiveReclassify(savedItemIds: Collection<Long>): List<ProcessingJob>

    /** 저장물에 메모를 써서 시작한 분류가 결과를 낸 적이 있는가(DONE 인 `MEMO_WRITTEN`). 저장물마다 한 번을 이미 쓴 것이다. */
    fun existsMemoWrittenResult(savedItemId: Long): Boolean

    /**
     * [memberIds] 회원들의 저장물에 [since] 이후 시작한 메모를 써서 한 분류(`MEMO_WRITTEN`) 수. 결과가 나온 것(DONE)만 세고, 지운 저장물의
     * 작업도 센다(하루 한도).
     */
    fun countMemoWrittenSince(memberIds: Collection<Long>, since: Instant): Long

    /**
     * [countMemoWrittenSince] 가 세는 작업과 아직 끝나지 않은 같은 작업. 새로 시작할 자리가 있는지 볼 때 쓴다. 따로 읽으면 그사이 끝난
     * 작업을 빠뜨리거나 두 번 세므로 한 번에 읽는다.
     */
    fun findMemoWrittenSince(memberIds: Collection<Long>, since: Instant): List<ProcessingJob>

    // 다시 정리(I-3) 작업은 ANALYZE · RETRY 다. 이 사유의 작업은 다시 정리 요청만 만든다. 이어지는 벡터 작업은 EMBED · RETRY 다.

    /** [savedItemIds] 중 진행 중(PENDING·QUEUED·RUNNING)인 다시 정리 작업. 정리(ANALYZE)와 이어지는 벡터(EMBED) 작업을 함께 본다. */
    fun findActiveRetry(savedItemIds: Collection<Long>): List<ProcessingJob>

    /**
     * [memberIds] 회원들의 저장물에 [since] 이후 받아들인 다시 정리 요청 수. 끝난 작업과 지운 저장물의 작업도 센다(하루 다시 정리 한도).
     * 모두 다시 정리(S-14)는 묶음으로 만들고, 요청 하나가 만든 작업은 생성 시각이 같아 한 번으로 센다.
     */
    fun countRetrySince(memberIds: Collection<Long>, since: Instant): Long

    /**
     * [savedItemIds] 마다 마지막으로 LLM 사용량 상한(`LLM_LIMIT_EXCEEDED`)으로 실패한 작업이 끝난 시각. 카테고리만 고르는
     * 자동 분류 정리 작업(재분류 `CATEGORY_CHANGED` · 메모 자동 분류 `MEMO_CLASSIFY` · `MEMO_WRITTEN`)은 빼고, 그 밖의 작업 종류 · 사유는 보지 않는다.
     * 그런 작업이 없으면 빠진다. 정리 한도로 실패한 날을 정하는 데 쓴다. 정리를 마무리하는 작업이면 무엇이든(메모 변경 벡터 포함)
     * 저장물을 정리 한도 실패로 만들 수 있기 때문이다. 자동 분류 작업은 처리 상태 · 실패 원인을 바꾸지 않는다.
     */
    fun findLatestLlmLimitFailedAt(savedItemIds: Collection<Long>): Map<Long, Instant>

    /** 저장물들의 작업 행을 상태와 상관없이 모두 없앤다. 탈퇴한 회원의 데이터를 지울 때만 부른다. 없앤 수를 돌려준다. */
    fun purge(savedItemIds: Collection<Long>): Int
}
