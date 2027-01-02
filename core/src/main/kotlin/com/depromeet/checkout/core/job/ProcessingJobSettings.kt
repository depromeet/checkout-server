package com.depromeet.checkout.core.job

import java.time.Duration

/**
 * 처리 작업 설정. 값은 실행 모듈이 환경변수로 채운다(`docs/deployment.md` 6절).
 *
 * @property maxAttempts DB 시도 횟수 상한. 이 횟수째 실행이 실패하면 재시도할 수 있는 실패라도 FAILED 로 끝낸다
 * @property runningTimeout 이보다 오래 RUNNING 인 작업은 멈춘 것으로 본다. 큐의 가시성 제한 시간과 맞춘다
 * @property republishAfter 이보다 오래 PENDING·QUEUED 인 작업은 발행이 빠졌거나 메시지를 잃은 것으로 보고 다시 발행한다.
 *   차례를 기다리는 작업([ProcessingJob.waitsForTurn])의 PENDING 은 뺀다
 * @property republishBatchSize 재발행 한 번에 다루는 작업 수
 * @property waitingInFlight 차례를 기다리는 작업(묶음 · 자동으로 한 번 더 정리)을 큐와 워커에 한꺼번에 올려 두는 수. 큐에는 순서가 없어, 하나씩 요청한 작업이
 *   뒤에서 오래 기다리지 않게 조금씩 올린다
 * @property retryDelay 재시도할 수 있는 실패 뒤 다시 실행하기까지 기다리는 시간. 정리 5분 안에 3번 시도하도록 [runningTimeout] 보다 짧게 둔다
 */
data class ProcessingJobSettings(
    val maxAttempts: Int,
    val runningTimeout: Duration,
    val republishAfter: Duration,
    val republishBatchSize: Int,
    val retryDelay: Duration,
    val waitingInFlight: Int,
) {
    init {
        require(maxAttempts >= 1) { "시도 횟수 상한은 1 이상이다" }
        require(!runningTimeout.isNegative && !runningTimeout.isZero) { "실행 제한 시간은 0 보다 길다" }
        require(!republishAfter.isNegative && !republishAfter.isZero) { "재발행 대기 시간은 0 보다 길다" }
        require(republishBatchSize >= 1) { "재발행 묶음 크기는 1 이상이다" }
        require(waitingInFlight >= 1) { "한꺼번에 올려 두는 작업 수는 1 이상이다" }
        require(!retryDelay.isNegative && retryDelay < runningTimeout) { "재시도 대기 시간은 0 이상이고 실행 제한 시간보다 짧다" }
    }
}
