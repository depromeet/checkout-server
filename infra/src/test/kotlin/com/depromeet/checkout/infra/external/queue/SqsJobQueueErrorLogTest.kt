package com.depromeet.checkout.infra.external.queue

import com.depromeet.checkout.core.job.JobQueueException
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import java.time.Duration
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 큐가 돌려준 오류 코드를 로그 수준으로 가르는지 본다. ElasticMQ 는 권한 오류를 내지 않아 가짜 HTTP 서버로 응답을 만든다. */
@ExtendWith(OutputCaptureExtension::class)
class SqsJobQueueErrorLogTest {
    private val server = MockWebServer().also { it.start() }
    private val sqsClient = SqsClients.create("ap-southeast-2", server.url("/").toUri())
    private val queue = SqsJobQueue(
        sqsClient,
        server.url("/$ACCOUNT/jobs").toString(),
        visibilityTimeout = Duration.ofSeconds(1),
        waitTime = Duration.ofSeconds(1),
    )

    @AfterEach
    fun close() {
        sqsClient.close()
        server.close()
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "AccessDenied",
            "AccessDeniedException",
            "NotAuthorized",
            "OptInRequired",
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
            "InvalidAddress",
            "QueueDoesNotExist",
        ],
    )
    fun `권한 · 인증 · 설정 오류면 오류 코드와 함께 ERROR 로 남긴다`(code: String, output: CapturedOutput) {
        respond(status = 403, code = code)

        assertThrows<JobQueueException> { queue.receive(1) }

        val line = output.failureLine()
        assertTrue(" ERROR " in line, line)
        assertTrue(line.endsWith("SQS 호출이 실패했다: step=받기, status=403, vendorCode=$code"), line)
    }

    @Test
    fun `없는 큐는 SQS 가 헤더로 주는 옛 오류 코드로 와도 ERROR 로 남긴다`(output: CapturedOutput) {
        respond(
            status = 400,
            code = "QueueDoesNotExist",
            queryError = "AWS.SimpleQueueService.NonExistentQueue;Sender",
        )

        assertThrows<JobQueueException> { queue.receive(1) }

        val line = output.failureLine()
        assertTrue(" ERROR " in line, line)
        assertTrue(line.endsWith("vendorCode=AWS.SimpleQueueService.NonExistentQueue"), line)
    }

    @Test
    fun `발행도 받기와 같은 기준으로 ERROR 를 남긴다`(output: CapturedOutput) {
        respond(status = 403, code = "AccessDenied")

        assertThrows<JobQueueException> { queue.publish(1) }

        val line = output.failureLine()
        assertTrue(" ERROR " in line, line)
        assertTrue(line.endsWith("step=발행, status=403, vendorCode=AccessDenied"), line)
    }

    @Test
    fun `서버 오류는 오류 코드와 함께 WARN 으로 남긴다`(output: CapturedOutput) {
        respond(status = 500, code = "InternalError")

        assertThrows<JobQueueException> { queue.receive(1) }

        val line = output.failureLine()
        assertTrue(" WARN " in line, line)
        assertTrue(line.endsWith("status=500, vendorCode=InternalError"), line)
    }

    @Test
    fun `호출 한도 초과는 403 으로 와도 WARN 으로 남긴다`(output: CapturedOutput) {
        respond(status = 403, code = "RequestThrottled")

        assertThrows<JobQueueException> { queue.receive(1) }

        val line = output.failureLine()
        assertTrue(" WARN " in line, line)
        assertTrue(line.endsWith("status=403, vendorCode=RequestThrottled"), line)
    }

    @Test
    fun `큐 주소와 응답 메시지는 남기지 않는다`(output: CapturedOutput) {
        respond(status = 403, code = "AccessDenied")

        assertThrows<JobQueueException> { queue.receive(1) }

        output.failureLine()
        assertFalse(ACCOUNT in output.out, output.out)
        assertFalse(MESSAGE in output.out, output.out)
    }

    @Test
    fun `응답을 받지 못한 실패는 오류 코드가 없어 부른 쪽 로그에 맡긴다`(output: CapturedOutput) {
        server.close()

        assertThrows<JobQueueException> { queue.receive(1) }

        assertFalse(FAILURE in output.out, output.out)
    }

    /** SDK 가 다시 시도해도 같은 오류로 답한다. */
    private fun respond(status: Int, code: String, queryError: String? = null) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = MockResponse.Builder()
                .code(status)
                .addHeader("Content-Type", "application/x-amz-json-1.0")
                .apply { queryError?.let { addHeader("x-amzn-query-error", it) } }
                .body("""{"__type":"com.amazonaws.sqs#$code","message":"$MESSAGE"}""")
                .build()
        }
    }

    private fun CapturedOutput.failureLine(): String = out.lines().single { FAILURE in it }

    companion object {
        private const val ACCOUNT = "123456789012"
        private const val MESSAGE = "private-message"
        private const val FAILURE = "SQS 호출이 실패했다"
    }
}
