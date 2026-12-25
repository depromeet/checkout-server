package com.depromeet.checkout.infra.external.image

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.image.ImageError
import com.depromeet.checkout.core.image.ImageFile
import com.depromeet.checkout.core.image.ImageFolder
import com.depromeet.checkout.core.image.ImageKey
import com.depromeet.checkout.core.image.ImageStorage
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.assertTimeoutPreemptively
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.core.env.MapPropertySource
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.core.exception.SdkClientException
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.presigner.S3Presigner
import java.net.ServerSocket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.function.Supplier
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** S3 호환 서버 S3Mock 에서 실제 S3 클라이언트로 올리기 · 주소로 받기 · 지우기를 확인한다. S3Mock 은 서명과 기한을 검사하지 않는다. */
class S3ImageStorageTest {
    private val key = ImageKey.create(ImageFolder.PHOTO)
    private val image = ImageFile(byteArrayOf(1, 2, 3), "image/png")

    @Test
    fun `올린 이미지를 받은 주소로 그대로 읽는다`() {
        val storage = storage()

        storage.upload(key, image)

        val response = get(storage.viewUrl(key))
        assertEquals(200, response.statusCode())
        assertContentEquals(byteArrayOf(1, 2, 3), response.body())
        assertEquals("image/png", response.headers().firstValue("Content-Type").get())
    }

    @Test
    fun `받은 이미지를 브라우저가 다시 쓸 수 있게 한다`() {
        val storage = storage()

        storage.upload(key, image)

        val cacheControl = get(storage.viewUrl(key)).headers().firstValue("Cache-Control").get()
        assertEquals("private, max-age=7200, immutable", cacheControl)
    }

    @Test
    fun `지운 이미지는 읽을 수 없다`() {
        val storage = storage()
        storage.upload(key, image)

        storage.delete(key)

        assertEquals(404, get(storage.viewUrl(key)).statusCode())
    }

    @Test
    fun `없는 이미지를 지워도 실패하지 않는다`() {
        storage().delete(key)
    }

    @Test
    fun `같은 시간대에는 같은 주소를 준다`() {
        val first = storage(at("2026-12-24T10:00:00Z")).viewUrl(key)
        val last = storage(at("2026-12-24T10:59:59Z")).viewUrl(key)

        assertEquals(first, last)
    }

    @Test
    fun `다음 시간대에는 새 주소를 준다`() {
        val before = storage(at("2026-12-24T10:59:59Z")).viewUrl(key)
        val after = storage(at("2026-12-24T11:00:00Z")).viewUrl(key)

        assertNotEquals(before, after)
    }

    @Test
    fun `주소는 받은 때부터 1시간 넘게 2시간까지 열린다`() {
        val start = Instant.parse("2026-12-24T10:00:00Z")
        val end = Instant.parse("2026-12-24T10:59:59Z")

        assertEquals(Duration.ofHours(2), Duration.between(start, expiresAt(storage(FixedClock(start)).viewUrl(key))))
        assertEquals(
            Duration.ofHours(1).plusSeconds(1),
            Duration.between(end, expiresAt(storage(FixedClock(end)).viewUrl(key))),
        )
    }

    /** S3Mock 이 서명을 검사하지 않아, AWS SDK 의 주소 생성기가 같은 시각에 만든 서명과 비교한다. */
    @Test
    fun `AWS SDK 의 주소 생성기와 같은 서명을 만든다`() {
        val presigned = S3Presigner.builder()
            .region(Region.of(REGION))
            .credentialsProvider(CREDENTIALS)
            .build()
            .use { presigner ->
                presigner.presignGetObject { request ->
                    request.signatureDuration(Duration.ofHours(2)).getObjectRequest { it.bucket(BUCKET).key(key.value) }
                }.url().toURI()
            }
        val signedAt = Instant.from(AMZ_DATE.parse(queryOf(presigned).getValue("X-Amz-Date")))

        val signed = S3ImageUrlSigner(Region.of(REGION), CREDENTIALS)
            .sign(URI("https://${presigned.host}${presigned.path}"), signedAt, Duration.ofHours(2))

        assertEquals(queryOf(presigned), queryOf(signed))
    }

    @Test
    fun `호출 한도에 걸리면 IMAGE_RATE_LIMITED 다`() {
        val error = uploadErrorOf(503, "SlowDown")

        assertEquals(ImageError.IMAGE_RATE_LIMITED, error.errorCode)
    }

    @Test
    fun `그 밖의 응답 오류는 IMAGE_UNAVAILABLE 이고 상태와 오류 코드만 남긴다`() {
        val error = uploadErrorOf(403, "AccessDenied")

        assertEquals(ImageError.IMAGE_UNAVAILABLE, error.errorCode)
        assertEquals("S3 호출이 실패했다: status=403, vendorCode=AccessDenied", error.detail)
        assertNull(error.cause)
        assertFalse(error.stackTraceToString().contains(key.value))
    }

    @Test
    fun `연결하지 못하면 IMAGE_UNAVAILABLE 이다`() {
        val closedPort = MockWebServer().use {
            it.start()
            it.port
        }

        val error = assertThrows<AppException> {
            storage(endpoint = URI("http://localhost:$closedPort")).upload(key, image)
        }

        assertEquals(ImageError.IMAGE_UNAVAILABLE, error.errorCode)
        assertTrue(error.detail.orEmpty().startsWith("S3 호출이 실패했다: cause="), error.detail)
    }

    @Test
    fun `지울 때 S3 가 답하지 않으면 오래 기다리지 않고 IMAGE_UNAVAILABLE 이다`() {
        // 연결만 받고 답하지 않는 서버
        ServerSocket(0).use { silent ->
            val storage = storage(endpoint = URI("http://localhost:${silent.localPort}"))

            val error = assertTimeoutPreemptively<AppException>(Duration.ofSeconds(6)) {
                assertThrows<AppException> { storage.delete(key) }
            }

            assertEquals(ImageError.IMAGE_UNAVAILABLE, error.errorCode)
        }
    }

    @Test
    fun `볼 주소를 만들 때 자격 증명을 찾지 못하면 IMAGE_UNAVAILABLE 이다`() {
        val noCredentials = AwsCredentialsProvider { throw SdkClientException.create("자격 증명 없음") }
        val error = S3Client.builder().region(Region.of(REGION)).credentialsProvider(noCredentials).build().use { s3 ->
            val signer = S3ImageUrlSigner(Region.of(REGION), noCredentials)
            assertThrows<AppException> { S3ImageStorage(s3, BUCKET, signer, FixedClock(NOW)).viewUrl(key) }
        }

        assertEquals(ImageError.IMAGE_UNAVAILABLE, error.errorCode)
    }

    @Test
    fun `서버가 꺼지면 S3 연결을 닫는다`() {
        val context = AnnotationConfigApplicationContext().apply {
            environment.propertySources.addFirst(
                MapPropertySource(
                    "test",
                    mapOf(
                        "image.storage.bucket" to BUCKET,
                        "image.storage.region" to REGION,
                        "image.storage.endpoint" to s3MockEndpoint.toString(),
                    ),
                ),
            )
            registerBean(Clock::class.java, Supplier { FixedClock(NOW) })
            register(S3ImageStorageConfig::class.java)
            refresh()
        }
        val storage = context.getBean(ImageStorage::class.java)
        storage.upload(key, image)

        context.close()

        assertFails { storage.upload(key, image) }
    }

    private fun uploadErrorOf(status: Int, code: String): AppException = MockWebServer().use { server ->
        repeat(5) {
            server.enqueue(
                MockResponse.Builder().code(status)
                    .body("<Error><Code>$code</Code><Message>$BUCKET/${key.value}</Message></Error>").build(),
            )
        }
        server.start()
        assertThrows<AppException> { storage(endpoint = URI("http://localhost:${server.port}")).upload(key, image) }
    }

    private fun at(instant: String) = FixedClock(Instant.parse(instant))

    private fun storage(clock: Clock = FixedClock(NOW), endpoint: URI = s3MockEndpoint) =
        S3ImageStorages.create(BUCKET, REGION, endpoint, clock)

    private fun get(url: String): HttpResponse<ByteArray> =
        http.send(HttpRequest.newBuilder(URI(url)).build(), HttpResponse.BodyHandlers.ofByteArray())

    private fun expiresAt(url: String): Instant {
        val query = queryOf(URI(url))
        return Instant.from(AMZ_DATE.parse(query.getValue("X-Amz-Date")))
            .plusSeconds(query.getValue("X-Amz-Expires").toLong())
    }

    private fun queryOf(uri: URI): Map<String, String> =
        uri.query.split('&').associate { it.substringBefore('=') to it.substringAfter('=') }

    companion object {
        private const val BUCKET = "images"
        private const val REGION = "ap-southeast-2"
        private val NOW = Instant.parse("2026-12-24T10:30:00Z")
        private val AMZ_DATE = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)
        private val CREDENTIALS = StaticCredentialsProvider.create(AwsBasicCredentials.create("test", "test"))
        private val http = HttpClient.newHttpClient()

        private val s3Mock = GenericContainer("adobe/s3mock:5.2.3")
            .withExposedPorts(9090)
            .withEnv("COM_ADOBE_TESTING_S3MOCK_STORE_INITIAL_BUCKETS", BUCKET)
            .waitingFor(Wait.forHttp("/favicon.ico").forPort(9090).forStatusCode(200))
            .also { it.start() }
        private val s3MockEndpoint = URI("http://${s3Mock.host}:${s3Mock.getMappedPort(9090)}")
    }
}
