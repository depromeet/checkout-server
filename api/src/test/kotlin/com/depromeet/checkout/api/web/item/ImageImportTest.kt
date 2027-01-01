package com.depromeet.checkout.api.web.item

import com.depromeet.checkout.api.web.common.TestJwt
import com.depromeet.checkout.core.image.FakeImageStorage
import com.depromeet.checkout.core.image.ImageUpload
import com.depromeet.checkout.core.image.pngBytes
import com.depromeet.checkout.core.member.MemberRepository
import com.depromeet.checkout.core.member.signUpAgreed
import com.depromeet.checkout.infra.storage.postgresql.PostgreSqlContainerConfiguration
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpRequest.BodyPublishers
import java.net.http.HttpResponse
import java.net.http.HttpResponse.BodyHandlers
import java.time.Instant
import java.util.Base64
import java.util.UUID
import kotlin.test.assertContains
import kotlin.test.assertEquals

/**
 * 이미지 올리기(I-10) · 담기(I-11). multipart 해석과 크기 상한은 Tomcat 이 하므로 MockMvc 가 아니라 실제 HTTP 로 부른다.
 * S3 만 가짜 저장소로 바꾼다. S3 구현은 `infra` 테스트가 본다.
 */
@SpringBootTest(
    webEnvironment = WebEnvironment.RANDOM_PORT,
    properties = [
        "SQS_QUEUE_URL=http://localhost:9324/000000000000/test",
        "SQS_REGION=ap-southeast-2",
        "WORKER_ENABLED=false",
        "SCHEDULER_ENABLED=false",
        "ITEM_IMAGE_ENABLED=true",
    ],
)
@Import(PostgreSqlContainerConfiguration::class, ImageImportTest.FakeStorageConfig::class)
class ImageImportTest {
    @LocalServerPort
    private var port: Int = 0

    @Autowired
    private lateinit var memberRepository: MemberRepository

    private val client = HttpClient.newHttpClient()
    private var memberId: Long = 0

    @BeforeEach
    fun signUp() {
        memberId = memberRepository.signUpAgreed("image-${UUID.randomUUID()}")
    }

    @Test
    fun `이미지를 올리고 담으면 상세에서 이미지 주소를 준다`() {
        val uploaded = upload(pngBytes())
        assertEquals(201, uploaded.statusCode(), uploaded.body())
        assertContains(uploaded.body(), "\"alreadySaved\":false,\"savedItemId\":null")
        val imageId = Regex("\"imageId\":\"([^\"]+)\"").find(uploaded.body())!!.groupValues[1]

        val saved = save(imageId)
        assertEquals(201, saved.statusCode(), saved.body())
        assertContains(saved.body(), "\"itemType\":\"IMAGE\"")
        assertContains(saved.body(), "\"imageLimit\":{\"used\":1,\"limit\":50,")
        val itemId = Regex("\"itemId\":(\\d+)").find(saved.body())!!.groupValues[1]

        val detail = send(request("/api/v1/items/$itemId").GET())
        assertContains(detail.body(), "\"originalUrl\":\"https://images.example.com/photos/")

        assertEquals(200, save(imageId).statusCode())
        val again = upload(pngBytes())
        assertEquals(200, again.statusCode())
        assertContains(again.body(), "\"imageId\":null,\"alreadySaved\":true,\"savedItemId\":$itemId")
    }

    @Test
    fun `이미지 여러 장을 올리고 한 번에 담으면 보낸 순서대로 보이고 이미지 한도만 준다`() {
        val ids = listOf(1, 2).map { size ->
            val uploaded = upload(pngBytes().copyOf(pngBytes().size + size))
            Regex("\"imageId\":\"([^\"]+)\"").find(uploaded.body())!!.groupValues[1]
        }
        val body = ids.joinToString(
            prefix = "{\"requestId\":\"${UUID.randomUUID()}\",\"type\":\"IMAGE\",\"imageIds\":[",
            postfix = "]}",
        ) { "\"$it\"" }

        val saved = post("/api/v1/import/batches", body)

        assertEquals(201, saved.statusCode(), saved.body())
        assertContains(saved.body(), "\"type\":\"IMAGE\",\"status\":\"DONE\",\"totalCount\":2,\"finishedCount\":2")
        assertContains(saved.body(), "\"limit\":{\"used\":2,\"limit\":50,")
        assertEquals(200, post("/api/v1/import/batches", body).statusCode())
        val limits = send(request("/api/v1/import/limits").GET())
        assertContains(limits.body(), "\"imageBatchMax\":20")
        assertContains(limits.body(), "\"save\":{\"used\":0,\"limit\":500,")
    }

    @Test
    fun `이미지를 담으면 남은 한도에서 이미지만 줄고 링크는 일주일 500개 그대로다`() {
        val uploaded = upload(pngBytes())
        save(Regex("\"imageId\":\"([^\"]+)\"").find(uploaded.body())!!.groupValues[1])

        val limits = send(request("/api/v1/import/limits").GET())

        assertEquals(200, limits.statusCode(), limits.body())
        assertContains(limits.body(), "\"save\":{\"used\":0,\"limit\":500,")
        assertContains(limits.body(), "\"saveByType\":{\"link\":{\"used\":0,\"limit\":500,")
        assertContains(limits.body(), "\"image\":{\"used\":1,\"limit\":50,")
    }

    @Test
    fun `10MB 파일은 받고 넘으면 400, 요청 본문 상한도 넘으면 413 이다`() {
        assertEquals(201, upload(pngBytes().copyOf(ImageUpload.MAX_BYTES)).statusCode())

        mapOf(ImageUpload.MAX_BYTES + 1 to 400, 20 * 1024 * 1024 to 413).forEach { (size, httpStatus) ->
            val response = upload(pngBytes().copyOf(size))
            assertEquals(httpStatus, response.statusCode())
            assertContains(response.body(), "\"code\":\"IMAGE_TOO_LARGE\"")
        }
    }

    @Test
    fun `이미지가 아니면 400 IMAGE_UNSUPPORTED_TYPE 이다`() {
        val response = upload("글".toByteArray())

        assertEquals(400, response.statusCode())
        assertContains(response.body(), "\"code\":\"IMAGE_UNSUPPORTED_TYPE\"")
    }

    @Test
    fun `file 이 없거나 multipart 를 읽을 수 없으면 400 INVALID_INPUT 이다`() {
        val noFile = upload(pngBytes(), name = "other")
        val broken = send(
            request("/api/v1/import/images").header("Content-Type", "multipart/form-data")
                .POST(BodyPublishers.ofString("x")),
        )

        listOf(noFile, broken).forEach {
            assertEquals(400, it.statusCode(), it.body())
            assertContains(it.body(), "\"code\":\"INVALID_INPUT\"")
        }
    }

    @Test
    fun `originalHash 가 같으면 파일이 달라도 이미 담은 이미지이고 형식이 틀리면 400 INVALID_INPUT 이다`() {
        val hash = "a".repeat(64)
        val uploaded = upload(pngBytes(seed = 1), originalHash = hash)
        assertEquals(201, uploaded.statusCode(), uploaded.body())
        save(Regex("\"imageId\":\"([^\"]+)\"").find(uploaded.body())!!.groupValues[1])

        val again = upload(pngBytes(seed = 2), originalHash = hash)
        assertEquals(200, again.statusCode(), again.body())
        assertContains(again.body(), "\"alreadySaved\":true")

        val invalid = upload(pngBytes(seed = 3), originalHash = "x")
        assertEquals(400, invalid.statusCode(), invalid.body())
        assertContains(invalid.body(), "\"code\":\"INVALID_INPUT\"")
    }

    @Test
    fun `없는 이미지를 담으면 400 ITEM_IMAGE_NOT_FOUND 다`() {
        val response = save(UUID.randomUUID().toString())

        assertEquals(400, response.statusCode())
        assertContains(response.body(), "\"code\":\"ITEM_IMAGE_NOT_FOUND\"")
    }

    private fun save(imageId: String) = post("/api/v1/items/images", """{"imageId":"$imageId","memo":"메모"}""")

    private fun post(path: String, json: String) =
        send(request(path).header("Content-Type", "application/json").POST(BodyPublishers.ofString(json)))

    /** 브라우저의 `FormData` 처럼 글자 칸에는 Content-Type 을 넣지 않는다. */
    private fun upload(content: ByteArray, name: String = "file", originalHash: String? = null): HttpResponse<String> {
        val hashPart = originalHash?.let {
            "--$BOUNDARY\r\nContent-Disposition: form-data; name=\"originalHash\"\r\n\r\n$it\r\n"
        }.orEmpty()
        val head = "$hashPart--$BOUNDARY\r\nContent-Disposition: form-data; name=\"$name\"; filename=\"a.png\"\r\n" +
            "Content-Type: image/png\r\n\r\n"
        val body = head.toByteArray() + content + "\r\n--$BOUNDARY--\r\n".toByteArray()
        return send(
            request("/api/v1/import/images").header("Content-Type", "multipart/form-data; boundary=$BOUNDARY")
                .POST(BodyPublishers.ofByteArray(body)),
        )
    }

    private fun request(path: String) = HttpRequest.newBuilder(URI("http://localhost:$port$path"))
        .header("Authorization", "Bearer ${TestJwt.token(memberId, issuedAt = Instant.now())}")

    private fun send(request: HttpRequest.Builder): HttpResponse<String> =
        client.send(request.build(), BodyHandlers.ofString())

    @TestConfiguration(proxyBeanMethods = false)
    class FakeStorageConfig {
        @Bean
        @Primary
        fun fakeImageStorage() = FakeImageStorage()
    }

    companion object {
        private const val BOUNDARY = "test-boundary"

        /** [TestJwt.KEY] 와 같은 키. 앱의 실제 토큰 검증기가 [TestJwt.token] 을 받아들이게 한다. */
        @JvmStatic
        @DynamicPropertySource
        fun jwtSecret(registry: DynamicPropertyRegistry) {
            registry.add("jwt.secret") { Base64.getEncoder().encodeToString(TestJwt.KEY.encoded) }
        }
    }
}
