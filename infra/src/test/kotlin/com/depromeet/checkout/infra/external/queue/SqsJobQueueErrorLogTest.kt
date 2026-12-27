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
import software.amazon.awssdk.core.exception.SdkClientException
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.sqs.SqsClient
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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
    fun `응답을 받지 못한 실패는 단계와 안쪽 예외 종류를 WARN 으로 남긴다`(output: CapturedOutput) {
        server.close()

        val thrown = assertThrows<JobQueueException> { queue.publish(1) }

        val line = output.failureLine()
        val inner = checkNotNull(thrown.cause?.cause)
        assertTrue(" WARN " in line, line)
        assertTrue(line.endsWith("SQS 호출이 실패했다: step=발행, cause=${inner.javaClass.simpleName}"), line)
    }

    @Test
    fun `자격 증명을 찾지 못한 실패는 응답이 없어도 ERROR 로 남긴다`(output: CapturedOutput) {
        SqsClient.builder()
            .region(Region.AP_SOUTHEAST_2)
            .endpointOverride(server.url("/").toUri())
            .credentialsProvider { throw SdkClientException.create(MESSAGE) }
            .build()
            .use { client ->
                val noKey = SqsJobQueue(client, server.url("/$ACCOUNT/jobs").toString(), Duration.ofSeconds(1))
                assertThrows<JobQueueException> { noKey.publish(1) }
            }

        val line = output.failureLine()
        assertTrue(" ERROR " in line, line)
        assertTrue(line.endsWith("step=발행, cause=SdkClientException"), line)
        assertFalse(MESSAGE in output.out, output.out)
    }

    @Test
    fun `앱 종료로 끊긴 받기는 남기지 않는다`(output: CapturedOutput) {
        val requested = CountDownLatch(1)
        val release = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requested.countDown()
                release.await(10, TimeUnit.SECONDS)
                return MockResponse.Builder().code(500).build()
            }
        }
        var thrown: Throwable? = null
        val receiving = Thread.ofVirtual().start { thrown = runCatching { queue.receive(1) }.exceptionOrNull() }
        try {
            assertTrue(requested.await(10, TimeUnit.SECONDS))
            receiving.interrupt()
            assertTrue(receiving.join(Duration.ofSeconds(10)))
        } finally {
            release.countDown()
        }

        assertTrue(thrown is JobQueueException, "$thrown")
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
