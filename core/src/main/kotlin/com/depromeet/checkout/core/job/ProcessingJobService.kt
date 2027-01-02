package com.depromeet.checkout.core.job

import com.depromeet.checkout.core.common.error.causeName
import com.depromeet.checkout.core.common.error.withoutForeignMessages
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration

/**
 * 처리 작업의 발행·수행·재발행. 흐름은 `docs/architecture.md` 8장 "비동기 처리 흐름"이다.
 *
 * 상태는 [ProcessingJobRepository] 의 조건부 UPDATE 로만 바꾼다. 외부 호출([JobHandler.handle])은 트랜잭션 밖에서 하고,
 * 실행 잡기·완료·실패 기록은 각각 따로 커밋된다.
 */
@Service
class ProcessingJobService(
    private val jobRepository: ProcessingJobRepository,
    private val jobQueue: JobQueue,
    handlers: List<JobHandler>,
    private val completion: JobCompletionService,
    private val settings: ProcessingJobSettings,
    private val clock: Clock,
) {
    private val handlers: Map<JobType, JobHandler> = handlers.associateBy { it.jobType }.also {
        require(it.size == handlers.size) { "작업 종류마다 수행 구현은 하나다" }
    }

    /** 커밋된 작업을 발행하고 QUEUED 로 바꾼다. 저장물과 작업을 저장한 트랜잭션이 커밋된 뒤에 부른다. */
    fun publish(jobId: Long) {
        jobQueue.publish(jobId)
        jobRepository.markQueued(jobId, clock.instant())
    }

    /**
     * 받은 메시지 한 건을 처리한다.
     *
     * - 실행을 잡지 못하면(이미 실행 중·완료·실패) 메시지만 지운다.
     * - 성공하면 결과 저장과 DONE 을 한 트랜잭션으로 하고 메시지를 지운다.
     * - 재시도할 수 있는 실패이고 시도 횟수 상한 미만이면 QUEUED 로 돌리고 메시지를 지우지 않는다. 재시도 대기([ProcessingJobSettings.retryDelay]) 뒤 큐가 다시 보낸다.
     * - 그 밖의 실패는 FAILED 로 끝내고 메시지를 지운다.
     */
    fun process(message: JobMessage) {
        val now = clock.instant()
        val attempt = jobRepository.start(message.jobId, now.minus(settings.runningTimeout), now)
        if (attempt == null) {
            jobQueue.delete(message)
            return
        }
        val job = checkNotNull(jobRepository.findById(message.jobId)) { "실행을 잡은 작업이 없다: jobId=${message.jobId}" }

        val failure = try {
            val handler = handlers[job.jobType]
                ?: throw JobFailure(JobServiceError.JOB_HANDLER_MISSING, detail = "jobType=${job.jobType}")
            handler.onStart(job)
            val result = handler.handle(job)
            val outcome = completion.complete(job.id!!, attempt, result)
            if (!outcome.completed) {
                log.info(
                    "차례가 지난 실행이라 결과를 버린다: jobId={}, savedItemId={}, attempt={}",
                    job.id,
                    job.savedItemId,
                    attempt,
                )
            }
            outcome.nextJobId?.let { publishNext(job, it) }
            null
        } catch (e: JobFailure) {
            e
        } catch (e: Exception) {
            // 우리 코드의 결함일 수 있어 사람이 볼 스택을 남긴다. 아래 실패 WARN 줄과 jobId · attempt 로 잇는다.
            log.error(
                "예상하지 못한 예외로 작업이 실패했다: jobId={}, savedItemId={}, attempt={}, code={}",
                job.id,
                job.savedItemId,
                attempt,
                JobServiceError.JOB_UNEXPECTED_ERROR.name,
                e.withoutForeignMessages(),
            )
            JobFailure(JobServiceError.JOB_UNEXPECTED_ERROR, detail = e.javaClass.simpleName, cause = e)
        }

        if (failure == null) {
            jobQueue.delete(message)
        } else {
            recordFailure(job, attempt, failure, message)
        }
    }

    /**
     * 발행이 빠졌거나 메시지를 잃은 작업, 멈춘 작업을 다시 발행한다. 다시 발행한 작업 수를 돌려준다.
     *
     * PENDING·QUEUED 작업은 [ProcessingJobRepository.markRepublished] 로 시각을 올린 작업만 발행한다. 여러 스케줄러가 겹쳐도
     * 하나만 발행하고, 다음 주기에 같은 작업을 또 발행하지 않는다.
     *
     * RUNNING 작업은 시각을 올리지 않고 발행한다. 시각을 올리면 [ProcessingJobRepository.start] 가 멈춘 작업으로 보지 않아
     * 다시 발행한 메시지로 실행을 잡지 못한다.
     */
    fun republishStale(): Int {
        val now = clock.instant()
        val queuedBefore = now.minus(settings.republishAfter)
        val stale = jobRepository.findStale(
            queuedBefore = queuedBefore,
            runningBefore = now.minus(settings.runningTimeout),
            limit = settings.republishBatchSize,
        )
        val republished = mutableListOf<ProcessingJob>()
        for (job in stale) {
            // 대기 작업은 시각을 올린 스케줄러만 발행한다. 0 건이면 다른 스케줄러나 워커가 먼저 바꿨다.
            val claimed =
                job.status == JobStatus.RUNNING || jobRepository.markRepublished(job.id!!, queuedBefore, now) == 1
            if (claimed && republish(job)) republished += job
        }
        if (republished.isNotEmpty()) {
            log.info(
                "멈춘 작업을 다시 발행했다: count={}, jobIds={}",
                republished.size,
                republished.take(LOGGED_JOB_IDS_MAX).map { it.id },
            )
        }
        return republished.size
    }

    /**
     * 차례를 기다리는 작업(묶음 · 자동으로 한 번 더 정리, [ProcessingJob.waitsForTurn])을 [ProcessingJobSettings.waitingInFlight] 개까지만
     * 큐에 올려 둔다. 끝난 만큼 다음 주기에 이어서 올린다. 발행한 작업 수를 돌려준다.
     *
     * 하나씩 요청한 작업이 먼저다(spec `be/api-import.md` 7절 '5분'). 그런 작업이 시작을 기다리면 이번 주기는 올리지 않는다.
     * [SINGLE_FIRST_FOR] 넘게 기다린 작업은 메시지를 잃은 것일 수 있어 보지 않는다. 여기에 막혀 묶음이 멈추면 안 된다.
     *
     * 두 스케줄러가 겹쳐 같은 작업을 두 번 발행해도 실행은 한 번만 잡힌다([ProcessingJobRepository.start]).
     *
     * 하나라도 발행하지 못하면 이번 주기는 거기서 멈춘다. 큐 장애면 나머지도 실패하고, 간격으로 도는 예약 작업은 스레드 하나를 나눠 써서
     * 응답을 기다리는 동안 정리 마감과 멈춘 채팅 답변 정리까지 밀린다.
     */
    fun publishWaiting(): Int {
        val now = clock.instant()
        if (jobRepository.existsWaitingSingle(since = now.minus(SINGLE_FIRST_FOR))) return 0
        val room = settings.waitingInFlight - jobRepository.countInFlightAfterWaiting()
        if (room <= 0) return 0
        return jobRepository.findNextWaiting(now, room).takeWhile(::publishInTurn).size
    }

    private fun publishInTurn(job: ProcessingJob): Boolean = try {
        publish(job.id!!)
        true
    } catch (e: Exception) {
        log.warn(
            "차례가 된 작업을 발행하지 못해 다음에 다시 한다: jobId={}, savedItemId={}, cause={}",
            job.id,
            job.savedItemId,
            causeName(e),
        )
        false
    }

    /**
     * 다시 발행한다. 실패해도 나머지 작업은 이어서 발행하고 실패한 작업만 빠진다. 시각을 이미 올린 작업은 [ProcessingJobSettings.republishAfter]
     * 뒤 다음 재발행에서 다시 잡힌다.
     */
    private fun republish(job: ProcessingJob): Boolean = try {
        jobQueue.publish(job.id!!)
        true
    } catch (e: Exception) {
        log.warn(
            "멈춘 작업을 다시 발행하지 못했다: jobId={}, savedItemId={}, cause={}",
            job.id,
            job.savedItemId,
            causeName(e),
        )
        false
    }

    private fun recordFailure(job: ProcessingJob, attempt: Int, failure: JobFailure, message: JobMessage) {
        val now = clock.instant()
        val detail = failure.message?.take(ProcessingJob.ERROR_DETAIL_MAX)
        // 원인은 종류만 남긴다. 예외 메시지에는 URL 같은 사용자 데이터가 들어 있을 수 있다.
        val cause = failure.cause?.let(::causeName)
        if (failure.retryable && attempt < settings.maxAttempts) {
            if (jobRepository.requeue(job.id!!, attempt, failure.errorCode, detail, now) == 0) {
                logOvertaken(job, attempt)
                return
            }
            log.warn(
                "작업 실패, 다시 시도한다: jobId={}, savedItemId={}, attempt={}, code={}, cause={}, detail={}",
                job.id,
                job.savedItemId,
                attempt,
                failure.errorCode,
                cause,
                detail,
            )
            retryLater(job, message)
            return
        }
        val failed = jobRepository.fail(job.id!!, attempt, failure.errorCode, detail, now) == 1
        if (!failed) {
            logOvertaken(job, attempt)
            jobQueue.delete(message)
            return
        }
        notifyFailed(job, failure)
        // 운영 경보 job-failed(user-features.yaml)가 조회한다: 문구 "작업 실패로 끝낸다"와 "code=<코드>," 형식.
        // code 는 detail 보다 앞에 둔다. 문구나 형식을 바꾸면 경보와 docs/deployment.md 대응 표를 함께 고친다.
        log.warn(
            "작업 실패로 끝낸다: jobId={}, savedItemId={}, attempt={}, code={}, cause={}, detail={}",
            job.id,
            job.savedItemId,
            attempt,
            failure.errorCode,
            cause,
            detail,
        )
        // 삭제는 마지막에 한다. 먼저 하다 예외가 나면 후처리와 위 로그를 건너뛰고, 다시 받아도 이미 FAILED 라 메시지만 지운다.
        // 처음 정리 · 다시 정리는 정리 5분 마감이 끝내 주지만, 원래 실패 사유 대신 일시적 오류로 남는다.
        jobQueue.delete(message)
    }

    /** 실패를 기록하려 했지만 다른 워커가 이미 이 작업을 다시 잡았거나 다른 쪽이 끝냈다(갱신 0건). */
    private fun logOvertaken(job: ProcessingJob, attempt: Int) {
        log.info(
            "차례가 지난 실행이라 실패 기록을 버린다: jobId={}, savedItemId={}, attempt={}",
            job.id,
            job.savedItemId,
            attempt,
        )
    }

    /** 재시도 대기 뒤 다시 받게 한다. 실패하면 가시성 제한 시간 뒤 큐가 다시 보낸다. */
    private fun retryLater(job: ProcessingJob, message: JobMessage) {
        try {
            jobQueue.retryLater(message, settings.retryDelay)
        } catch (e: Exception) {
            log.warn("재시도 대기를 줄이지 못했다: jobId={}, cause={}", job.id, causeName(e))
        }
    }

    /** 이어지는 작업은 커밋된 뒤 발행한다. 발행이 실패해도 [republishStale] 이 다시 보낸다. */
    private fun publishNext(job: ProcessingJob, nextJobId: Long) {
        try {
            publish(nextJobId)
        } catch (e: Exception) {
            log.warn(
                "이어지는 작업을 발행하지 못했다: jobId={}, savedItemId={}, nextJobId={}, cause={}",
                job.id,
                job.savedItemId,
                nextJobId,
                causeName(e),
            )
        }
    }

    private fun notifyFailed(job: ProcessingJob, failure: JobFailure) {
        val handler = handlers[job.jobType] ?: return
        try {
            handler.onFailed(job, failure).forEach { publishNext(job, it) }
        } catch (e: Exception) {
            log.warn(
                "작업 실패 후처리를 하지 못했다: jobId={}, savedItemId={}, cause={}",
                job.id,
                job.savedItemId,
                causeName(e),
            )
        }
    }

    companion object {
        /** 하나씩 요청한 작업이 시작을 기다릴 때 차례를 기다리는 작업이 비켜 주는 시간. */
        private val SINGLE_FIRST_FOR: Duration = Duration.ofMinutes(1)

        /** 재발행 로그에 남기는 작업 번호 수의 상한. */
        private const val LOGGED_JOB_IDS_MAX = 100

        private val log = LoggerFactory.getLogger(ProcessingJobService::class.java)
    }
}
