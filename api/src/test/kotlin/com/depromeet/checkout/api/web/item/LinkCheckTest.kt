package com.depromeet.checkout.api.web.item

import com.depromeet.checkout.api.web.common.TestJwt
import com.depromeet.checkout.core.member.MemberRepository
import com.depromeet.checkout.core.member.signUpAgreed
import com.depromeet.checkout.infra.storage.postgresql.PostgreSqlContainerConfiguration
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Import
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import tools.jackson.databind.json.JsonMapper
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
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 이미 담은 링크 확인(I-6)과 한 번에 담기(I-7). 큰 본문을 받는지는 Tomcat 이 정하므로 MockMvc 가 아니라 실제 HTTP 로 부른다.
 */
@SpringBootTest(
    webEnvironment = WebEnvironment.RANDOM_PORT,
    properties = [
        "SQS_QUEUE_URL=http://localhost:9324/000000000000/test",
        "SQS_REGION=ap-southeast-2",
        "WORKER_ENABLED=false",
        "SCHEDULER_ENABLED=false",
    ],
)
@Import(PostgreSqlContainerConfiguration::class)
@ExtendWith(OutputCaptureExtension::class)
class LinkCheckTest {
    @LocalServerPort
    private var port: Int = 0

    @Autowired
    private lateinit var memberRepository: MemberRepository

    @Autowired
    private lateinit var jsonMapper: JsonMapper

    private val client = HttpClient.newHttpClient()
    private var memberId: Long = 0

    @BeforeEach
    fun signUp() {
        memberId = memberRepository.signUpAgreed("link-check-${UUID.randomUUID()}")
    }

    @Test
    fun `링크마다 자리 번호와 판정과 linkKey 를 준다`() {
        assertEquals(201, post("/api/v1/items", """{"url":"https://example.com/saved"}""").statusCode())

        val response = check(
            """["https://example.com/saved","https://example.com/a","https://www.example.com/a","글",null]""",
        )

        assertEquals(200, response.statusCode(), response.body())
        val key = "\"linkKey\":\"[0-9a-f]{64}\""
        assertTrue(
            Regex(
                """\{"data":\{"results":\[\{"index":0,"status":"ALREADY_SAVED",$key},""" +
                    """\{"index":1,"status":"NEW",$key},\{"index":2,"status":"DUPLICATED",$key},""" +
                    """\{"index":3,"status":"INVALID","linkKey":null},""" +
                    """\{"index":4,"status":"INVALID","linkKey":null}]}}""",
            ).matches(response.body()),
            response.body(),
        )
    }

    @Test
    fun `본문이 3MB 여도 링크 1,000개를 모두 판정한다`() {
        // 한글은 한 글자가 3바이트라, 2,048자 안의 주소 1,000개로도 3MB 가 된다.
        val urls = (1..1_000).joinToString(",", "[", "]") { "\"https://example.com/$it/${"가".repeat(1_035)}\"" }
        assertTrue(urls.toByteArray().size > 3 * 1024 * 1024 - 20_000, "size=${urls.toByteArray().size}")

        val response = check(urls)

        assertEquals(200, response.statusCode())
        assertEquals(1_000, Regex("\"status\":\"NEW\"").findAll(response.body()).count())
    }

    @Test
    fun `urls 가 없거나 목록이 아니거나 비었거나 1,000개를 넘으면 400 INVALID_INPUT 이다`() {
        val tooMany = (1..1_001).joinToString(",", "[", "]") { "\"https://example.com/$it\"" }

        listOf("{}", """{"urls":null}""", """{"urls":[]}""", """{"urls":"x"}""", """{"urls":$tooMany}""").forEach {
            val response = post(PATH, it)
            assertEquals(400, response.statusCode(), response.body())
            assertContains(response.body(), "\"code\":\"INVALID_INPUT\"")
        }
    }

    @Test
    fun `1,000개를 넘으면 나머지 본문을 읽지 않고 거절한다`() {
        // 다 읽고 나서 세면 짧은 글자로 채운 본문이 수십만 개의 객체가 되어 앱 메모리가 바닥난다.
        val body = ("{\"urls\":[" + "\"a\",".repeat(700_000) + "\"a\"]}").byteInputStream()
        val size = body.available()

        assertFailsWith<TooManyElementsException> { jsonMapper.readValue(body, LinkCheckRequest::class.java) }

        val read = size - body.available()
        assertTrue(read < 20_000, "read=$read, size=$size")
    }

    @Test
    fun `성공해도 거절해도 받은 주소를 로그에 남기지 않는다`(output: CapturedOutput) {
        val secret = "private-page"
        val url = "https://example.com/$secret"
        val tooMany = List(1_001) { "\"$url\"" }.joinToString(",", "[", "]")

        assertEquals(200, check("""["$url","$secret"]""").statusCode())
        assertEquals(400, check(tooMany).statusCode())
        assertEquals(400, check("""["$url\u0000"]""").statusCode())
        assertEquals(400, check("""[{"url":"$url"}]""").statusCode())
        assertEquals(400, check("""["$url"""").statusCode())

        assertContains(output.all, "path=$PATH")
        assertContains(output.all, "fields=urls:TooManyElements")
        assertFalse(secret in output.all)
    }

    @Test
    fun `I-7 한 번에 담으면 진행 상황이 보이고 담아도 거절해도 받은 주소를 로그에 남기지 않는다`(output: CapturedOutput) {
        val secret = "private-page"
        val url = "https://example.com/$secret"

        val saved = post(BATCH_PATH, batch(url))
        assertEquals(201, saved.statusCode(), saved.body())
        assertContains(
            get("$BATCH_PATH/current").body(),
            "\"status\":\"PROCESSING\",\"totalCount\":1,\"finishedCount\":0",
        )
        assertEquals(200, post(BATCH_PATH, batch(url)).statusCode())
        assertEquals(409, post(BATCH_PATH, batch("$url/2")).statusCode())
        assertEquals(400, post(BATCH_PATH, batch("$url/2", secret)).statusCode())
        assertEquals(400, post(BATCH_PATH, batch("$url/${"a".repeat(2_048)}")).statusCode())
        assertEquals(400, post(BATCH_PATH, batch("$url\\u0000")).statusCode())

        assertContains(output.all, "path=$BATCH_PATH")
        assertFalse(secret in output.all)
    }

    private fun batch(vararg urls: String) = urls.joinToString(
        ",",
        """{"requestId":"${UUID.randomUUID()}","type":"LINK","links":[""",
        "]}",
    ) { """{"url":"$it"}""" }

    private fun check(urls: String): HttpResponse<String> = post(PATH, """{"urls":$urls}""")

    private fun post(path: String, body: String): HttpResponse<String> =
        send(request(path).header("Content-Type", "application/json").POST(BodyPublishers.ofString(body)))

    private fun get(path: String): HttpResponse<String> = send(request(path).GET())

    private fun request(path: String) = HttpRequest.newBuilder(URI("http://localhost:$port$path"))
        .header("Authorization", "Bearer ${TestJwt.token(memberId, issuedAt = Instant.now())}")

    private fun send(request: HttpRequest.Builder): HttpResponse<String> =
        client.send(request.build(), BodyHandlers.ofString())

    companion object {
        private const val PATH = "/api/v1/import/links/check"
        private const val BATCH_PATH = "/api/v1/import/batches"

        /** [TestJwt.KEY] 와 같은 키. 앱의 실제 토큰 검증기가 [TestJwt.token] 을 받아들이게 한다. */
        @JvmStatic
        @DynamicPropertySource
        fun jwtSecret(registry: DynamicPropertyRegistry) {
            registry.add("jwt.secret") { Base64.getEncoder().encodeToString(TestJwt.KEY.encoded) }
        }
    }
}
