package com.depromeet.checkout.core.job

/**
 * 작업 종류별 수행. [ProcessingJobService] 가 실행을 잡은 뒤 종류에 맞는 구현을 부른다.
 *
 * [handle] 은 트랜잭션 밖에서 불린다. 외부 호출(링크 수집, LLM, 임베딩)은 여기서 하고, DB 에 쓰지 않는다.
 * 저장할 것은 [JobResult] 로 돌려준다. 서비스가 작업 완료와 같은 트랜잭션에서 [JobResult.save] 를 부른다.
 *
 * 실패는 [JobFailure] 로 던진다. 다른 예외는 재시도할 수 있는 실패로 본다.
 */
interface JobHandler {
    val jobType: JobType

    /** 실행을 잡은 뒤 [handle] 전에 불린다. 트랜잭션 밖이고, 저장소 메서드가 스스로 커밋한다(저장물 화면 상태 등). */
    fun onStart(job: ProcessingJob) {}

    fun handle(job: ProcessingJob): JobResult

    /**
     * 작업이 FAILED 로 끝난 뒤 불린다. 다시 시도할 실패에는 불리지 않는다. 트랜잭션 밖이다.
     * 이어서 실행할 작업을 만들었으면 그 ID 를 돌려준다. 서비스가 바로 발행한다.
     */
    fun onFailed(job: ProcessingJob, failure: JobFailure): List<Long> = emptyList()
}

/**
 * 작업 결과 저장. 작업 완료(RUNNING → DONE)와 한 트랜잭션에서 불린다. 차례가 지난 실행이면 불리지 않는다.
 * 이어서 실행할 작업을 만들었으면 그 ID 를 돌려준다. 서비스가 커밋 뒤 발행한다.
 */
fun interface JobResult {
    fun save(): Long?

    companion object {
        val NOTHING = JobResult { null }
    }
}

/**
 * 작업 실패. 다시 시도할지는 [JobErrorCode.retryable] 이 정한다. 코드와 detail 에는
 * 사용자 데이터(URL, 저장 내용, LLM 응답)를 넣지 않는다. detail 은 작업 기록(last_error_detail)에 남는다.
 */
class JobFailure(code: JobErrorCode, detail: String? = null, cause: Throwable? = null) :
    RuntimeException(detail ?: code.name, cause) {
    val errorCode: String = code.name
    val retryable: Boolean = code.retryable

    init {
        require(errorCode.isNotBlank() && errorCode.length <= ProcessingJob.ERROR_CODE_MAX) {
            "오류 코드는 1~${ProcessingJob.ERROR_CODE_MAX}자다"
        }
    }
}
