package com.depromeet.checkout.worker.job

import com.depromeet.checkout.core.common.error.withoutForeignMessages
import com.depromeet.checkout.core.job.JobMessage
import com.depromeet.checkout.core.job.JobQueue
import com.depromeet.checkout.core.job.ProcessingJobService
import io.micrometer.observation.Observation
import io.micrometer.observation.ObservationRegistry
import org.slf4j.LoggerFactory
import java.time.Duration
import java.util.concurrent.ExecutorService
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * 작업 큐에서 메시지를 받아 [ProcessingJobService.process] 에 넘긴다. 동시에 처리하는 수는 [concurrency] 를 넘지 않는다.
 * 처리 칸이 빈 만큼만 받으므로, 받은 메시지가 처리를 기다리며 가시성 제한 시간을 써 버리지 않는다.
 *
 * 작업 하나를 `job.process` 구간으로 남긴다. 트레이싱이 켜져 있으면 작업마다 트레이스 하나가 되고, 그 안에 DB · LLM 구간이 붙는다.
 * 작업을 발행한 요청의 트레이스와는 잇지 않는다.
 */
class JobReceiver(
    private val jobQueue: JobQueue,
    private val service: ProcessingJobService,
    concurrency: Int,
    private val executor: ExecutorService,
    private val observationRegistry: ObservationRegistry = ObservationRegistry.NOOP,
) {
    init {
        require(concurrency >= 1) { "동시 처리 수는 1 이상이다" }
    }

    private val slots = Semaphore(concurrency)

    /** 처리 칸이 하나라도 빌 때까지 기다린다. */
    fun awaitFreeSlot() {
        slots.acquire()
        slots.release()
    }

    /** 빈 처리 칸 수만큼(최대 [JobQueue.MAX_RECEIVE]) 받아 처리를 시작한다. 받은 수를 돌려준다. 빈 칸이 없으면 받지 않는다. */
    fun pollOnce(): Int {
        val taken = takeFreeSlots()
        if (taken == 0) return 0
        val messages = try {
            jobQueue.receive(taken)
        } catch (e: Exception) {
            slots.release(taken)
            throw e
        }
        slots.release(taken - messages.size)
        messages.forEach { message ->
            executor.execute {
                val logged = arrayOfNulls<Exception>(1)
                try {
                    Observation.createNotStarted(PROCESS, observationRegistry)
                        .highCardinalityKeyValue(JOB_ID, message.jobId.toString())
                        .observe { processOrLog(message) { logged[0] = it } }
                } catch (e: Exception) {
                    // processOrLog 가 구간 안에서 남기고 다시 던진 예외면 그대로 둔다(구간을 에러로 남기려고 던진 것이다).
                    // 구간을 열거나 닫다가 난 예외는 남지 않았으므로 여기서 남긴다.
                    if (e !== logged[0]) {
                        log.error(
                            "작업 처리 구간에서 예외가 났다. 메시지는 큐가 다시 보낸다: jobId={}",
                            message.jobId,
                            e.withoutForeignMessages(),
                        )
                    }
                } finally {
                    slots.release()
                }
            }
        }
        return messages.size
    }

    /**
     * 처리가 잡지 못한 예외(실행 잡기 · 실패 기록 같은 저장소 오류)를 처리 구간 안에서 남기고 다시 던진다. 구간이 열린 동안 남겨야
     * 로그에 그 구간의 traceId 가 붙어, 트레이스에서 이 줄의 스택을 찾을 수 있다(`docs/deployment.md` "트레이스").
     * 메시지를 지우지 않았으므로 가시성 제한 시간 뒤 다시 오고, 5번 넘으면 DLQ 경보가 울린다.
     * 예외 메시지에 사용자 데이터가 있을 수 있어 메시지를 뺀 스택만 남긴다.
     */
    private fun processOrLog(message: JobMessage, onLogged: (Exception) -> Unit) {
        try {
            service.process(message)
        } catch (e: Exception) {
            log.error(
                "작업 처리 중 예외가 실행기로 올라왔다. 메시지는 큐가 다시 보낸다: jobId={}",
                message.jobId,
                e.withoutForeignMessages(),
            )
            onLogged(e)
            throw e
        }
    }

    /** 새 처리를 받지 않고, 진행 중인 처리를 [wait] 만큼 기다린 뒤 멈춘다. 끝나지 못한 작업은 큐가 다시 보낸다. */
    fun shutdown(wait: Duration) {
        executor.shutdown()
        if (!executor.awaitTermination(wait.toMillis(), TimeUnit.MILLISECONDS)) executor.shutdownNow()
    }

    private fun takeFreeSlots(): Int {
        var taken = 0
        while (taken < JobQueue.MAX_RECEIVE && slots.tryAcquire()) taken++
        return taken
    }

    companion object {
        private val log = LoggerFactory.getLogger(JobReceiver::class.java)
        private const val PROCESS = "job.process"
        private const val JOB_ID = "job.id"
    }
}
