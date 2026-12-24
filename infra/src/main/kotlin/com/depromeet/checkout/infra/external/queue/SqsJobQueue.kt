package com.depromeet.checkout.infra.external.queue

import com.depromeet.checkout.core.job.JobMessage
import com.depromeet.checkout.core.job.JobQueue
import com.depromeet.checkout.core.job.JobQueueException
import org.slf4j.LoggerFactory
import org.slf4j.event.Level
import software.amazon.awssdk.awscore.exception.AwsServiceException
import software.amazon.awssdk.core.exception.SdkException
import software.amazon.awssdk.services.sqs.SqsClient
import java.time.Duration

/**
 * SQS 작업 큐. 메시지 본문은 작업 ID 하나다.
 *
 * 받을 때 [visibilityTimeout] 을 직접 지정한다. 처리 작업의 멈춤 판정(ProcessingJobSettings.runningTimeout)과 같은 값을 써서
 * SQS 재전송과 DB 의 실행 잡기 조건이 어긋나지 않게 한다.
 */
class SqsJobQueue(
    private val sqsClient: SqsClient,
    private val queueUrl: String,
    private val visibilityTimeout: Duration,
    private val waitTime: Duration = LONG_POLLING,
) : JobQueue {
    override fun publish(jobId: Long) {
        call("발행") { sqsClient.sendMessage { it.queueUrl(queueUrl).messageBody(jobId.toString()) } }
    }

    override fun receive(maxMessages: Int): List<JobMessage> {
        require(maxMessages in 1..JobQueue.MAX_RECEIVE) { "한 번에 1~${JobQueue.MAX_RECEIVE}개를 받는다" }
        val response = call("받기") {
            sqsClient.receiveMessage {
                it.queueUrl(queueUrl)
                    .maxNumberOfMessages(maxMessages)
                    .waitTimeSeconds(waitTime.toSeconds().toInt())
                    .visibilityTimeout(visibilityTimeout.toSeconds().toInt())
            }
        }
        return response.messages().mapNotNull { message ->
            val jobId = message.body().toLongOrNull()
            // 작업 ID 가 아닌 메시지는 지우지 않는다. 최대 수신 횟수를 넘기면 DLQ 로 가서 사람이 본다.
            if (jobId == null) log.warn("작업 ID 가 아닌 메시지를 건너뛴다: messageId={}", message.messageId())
            jobId?.let { JobMessage(it, message.receiptHandle()) }
        }
    }

    override fun delete(message: JobMessage) {
        call("삭제") { sqsClient.deleteMessage { it.queueUrl(queueUrl).receiptHandle(message.receipt) } }
    }

    override fun retryLater(message: JobMessage, delay: Duration) {
        call("재시도 예약") {
            sqsClient.changeMessageVisibility {
                it.queueUrl(queueUrl).receiptHandle(message.receipt).visibilityTimeout(delay.toSeconds().toInt())
            }
        }
    }

    private fun <T> call(operation: String, block: () -> T): T = try {
        block()
    } catch (e: SdkException) {
        if (e is AwsServiceException) logFailure(operation, e)
        throw JobQueueException("작업 큐 $operation 실패: ${e.javaClass.simpleName}", e)
    }

    /**
     * 부른 쪽 로그에는 SDK 예외 종류만 남아 권한 문제인지 가를 수 없어, 큐가 준 오류 코드를 여기서 남긴다. 사람이 키 · 권한 · 큐 주소를
     * 고쳐야 하는 오류만 ERROR 다. 부른 쪽은 WARN 으로 남긴다. 응답을 받지 못한 실패(네트워크, 앱 종료로 끊긴 받기)와 자격 증명을 찾지
     * 못해 요청을 보내지 못한 실패는 오류 코드가 없어 남기지 않는다.
     */
    private fun logFailure(operation: String, e: AwsServiceException) {
        val code = e.awsErrorDetails()?.errorCode()
        val level = if (code in MISCONFIGURED_CODES) Level.ERROR else Level.WARN
        // 경보 app-error-spike(rules.yaml)가 ERROR 건수를 센다. 받기 루프가 5초마다 다시 시도해 권한 오류가 이어지면 경보가 울린다.
        log.atLevel(level).log("SQS 호출이 실패했다: step={}, status={}, vendorCode={}", operation, e.statusCode(), code)
    }

    companion object {
        /** SQS 롱 폴링 최대 대기 시간 */
        val LONG_POLLING: Duration = Duration.ofSeconds(20)

        /** 다시 시도해도 회복되지 않는 권한 · 인증 · 설정 오류. 같은 오류를 서비스마다 다른 이름으로 주는 것은 함께 둔다. */
        private val MISCONFIGURED_CODES = setOf(
            // 권한(IAM 정책, 고정 IP 조건)
            "AccessDenied",
            "AccessDeniedException",
            "NotAuthorized",
            "OptInRequired",
            // 액세스 키 · 서명(서버 시각이 어긋난 것 포함)
            "InvalidClientTokenId",
            "UnrecognizedClientException",
            "SignatureDoesNotMatch",
            "InvalidSignatureException",
            "ExpiredToken",
            "ExpiredTokenException",
            "MissingAuthenticationToken",
            "IncompleteSignature",
            "RequestExpired",
            "InvalidSecurity",
            // 큐 주소
            "InvalidAddress",
            "QueueDoesNotExist",
            "AWS.SimpleQueueService.NonExistentQueue",
        )

        private val log = LoggerFactory.getLogger(SqsJobQueue::class.java)
    }
}
