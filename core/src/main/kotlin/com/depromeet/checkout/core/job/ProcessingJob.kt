package com.depromeet.checkout.core.job

import java.time.Instant

/**
 * 저장물 처리 작업 한 건. SQS 메시지는 이 ID 만 나르고, 상태·시도 횟수·실패 기록은 여기에 둔다.
 *
 * 상태는 [ProcessingJobRepository] 의 조건부 UPDATE 로만 바꾼다. 늦은 갱신이나 중복 메시지가 상태를 덮지 않게 하려는 것이다.
 */
data class ProcessingJob(
    val id: Long?,
    val savedItemId: Long,
    val jobType: JobType,
    val reason: JobReason,
    val status: JobStatus,
    /** 워커가 실행을 시작한 횟수. 실패 판정의 기준이다. */
    val attemptCount: Int,
    val lastErrorCode: String?,
    val lastErrorDetail: String?,
    val statusChangedAt: Instant,
    val createdAt: Instant,
    val completedAt: Instant?,
) {
    init {
        require(attemptCount >= 0) { "시도 횟수는 0 이상이다" }
        require(lastErrorCode == null || lastErrorCode.length <= ERROR_CODE_MAX) {
            "오류 코드는 ${ERROR_CODE_MAX}자 이하다"
        }
        require(lastErrorDetail == null || lastErrorDetail.length <= ERROR_DETAIL_MAX) {
            "오류 내용은 ${ERROR_DETAIL_MAX}자 이하다"
        }
    }

    companion object {
        const val ERROR_CODE_MAX = 30
        const val ERROR_DETAIL_MAX = 500

        fun create(savedItemId: Long, jobType: JobType, reason: JobReason, now: Instant): ProcessingJob = ProcessingJob(
            id = null,
            savedItemId = savedItemId,
            jobType = jobType,
            reason = reason,
            status = JobStatus.PENDING,
            attemptCount = 0,
            lastErrorCode = null,
            lastErrorDetail = null,
            statusChangedAt = now,
            createdAt = now,
            completedAt = null,
        )
    }
}

enum class JobType {
    /** 링크 수집 + LLM 분석 */
    ANALYZE,

    /** 임베딩 생성 */
    EMBED,
}

/** 작업을 만든 사유. 사유를 더하면 분류([isProcessing], [isAutoClassify], [isMemoClassify])를 함께 정하고, 사유를 문자열로 적은 저장소 쿼리도 확인한다. */
enum class JobReason(
    /** 처음 정리 · 다시 정리인가. */
    val isProcessing: Boolean,
    /** 자동 분류(재분류 S-9 · 메모 자동 분류 S-6)의 사유인가. 이 사유의 ANALYZE 작업은 5분 제한과 철회 규칙을 따른다. */
    val isAutoClassify: Boolean,
    /** 메모로만 카테고리를 고르는 메모 자동 분류인가. [isAutoClassify] 의 일부다. */
    val isMemoClassify: Boolean,
) {
    INITIAL(isProcessing = true, isAutoClassify = false, isMemoClassify = false),
    CATEGORY_CHANGED(isProcessing = false, isAutoClassify = true, isMemoClassify = false),
    RETRY(isProcessing = true, isAutoClassify = false, isMemoClassify = false),

    /**
     * 한 번에 담은 것이 일시적 오류로 실패해 30분 뒤 자동으로 한 번 더 하는 정리(PRD IMPORT-03). 생성 시각은 정리할 때로 둔 앞날일 수 있다.
     * 이 앱은 만들지 않고, 남은 작업을 처음 정리와 같게 끝낸다. 다시 정리 횟수에 세지 않는다.
     * 이 사유를 만드는 다음 릴리스에서 운영을 이 앱으로 되돌려도 작업을 읽고 끝낼 수 있게 하려는 것이라, 이 앱이 먼저 운영에 나가야 한다.
     */
    AUTO_RETRY(isProcessing = true, isAutoClassify = false, isMemoClassify = false),

    /** 사용자가 메모를 바꿨다(S-6). 정리 실패 직후 저장된 메모로 만든 것과 예약 작업이 다시 만든 벡터도 같다. EMBED 작업만 이 사유로 만든다. */
    MEMO_CHANGED(isProcessing = false, isAutoClassify = false, isMemoClassify = false),

    /**
     * 정리 실패 저장물에 메모를 쓰거나 고쳐 메모로 카테고리를 고른다(S-6, PRD PROCESS-02). ANALYZE 작업만 이 사유로 만든다.
     * 화면에서는 재분류와 같이 분류 중 · 결과로 보이지만 하루 재분류 횟수에 세지 않는다.
     */
    MEMO_CLASSIFY(isProcessing = false, isAutoClassify = true, isMemoClassify = true),

    /**
     * 사용자가 메모를 써서 시작한 메모 자동 분류(PRD PROCESS-02). 이 앱은 만들지 않고, 남은 작업을 [MEMO_CLASSIFY] 와 같게 다룬다.
     * 정리 실패 저장물이면 분류하고, 정리 완료 저장물은 이 앱의 메모 자동 분류 대상이 아니라 분류하지 않는다.
     * 다만 대상이 아니게 되어 결과가 없으면 다음 릴리스가 한 번 쓴 것으로 세지 않게 실패로 끝낸다.
     * 이 사유를 만드는 다음 릴리스에서 운영을 이 앱으로 되돌려도 작업을 읽고 끝낼 수 있게 하려는 것이라, 이 앱이 먼저 운영에 나가야 한다.
     */
    MEMO_WRITTEN(isProcessing = false, isAutoClassify = true, isMemoClassify = true),
}

enum class JobStatus(
    /** 아직 끝나지 않았는가. */
    val isActive: Boolean,
) {
    PENDING(isActive = true),
    QUEUED(isActive = true),
    RUNNING(isActive = true),
    DONE(isActive = false),
    FAILED(isActive = false),
    ;

    companion object {
        /** 끝나지 않은 상태. JPQL · SQL 문자열은 부분 인덱스 조건과 글자를 맞추려고 이 값을 쓰지 않고 직접 적는다. */
        val ACTIVE: Set<JobStatus> = entries.filter { it.isActive }.toSet()
    }
}
