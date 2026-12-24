package com.depromeet.checkout.api.config

import com.depromeet.checkout.infra.storage.postgresql.PostgreSqlContainerConfiguration
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Import
import java.net.URI
import java.net.URLDecoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.test.assertContains

/**
 * 서버에서는 Caddy 가 HTTPS 를 받아 앱에 http 로 넘긴다. 앱이 프록시 헤더를 읽어야 Swagger 문서의 API 주소가 https 가 되고,
 * https 로 연 Swagger 화면에서 API 를 부를 수 있다(mixed content). 헤더를 읽는 곳이 Tomcat 이라 실제 서버를 띄워 확인한다.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "SQS_QUEUE_URL=http://localhost:9324/000000000000/test",
        "SQS_REGION=ap-southeast-2",
        "WORKER_ENABLED=false",
        "SCHEDULER_ENABLED=false",
        "APPLE_WEB_CLIENT_ID=com.example.web",
        "KAKAO_CLIENT_ID=kakao-key",
    ],
)
@Import(PostgreSqlContainerConfiguration::class)
class ForwardedHeadersTest {
    @LocalServerPort
    private var port: Int = 0

    @Test
    fun `프록시가 https 로 받았다고 알리면 Swagger 문서의 API 주소가 https 다`() {
        val request = HttpRequest.newBuilder(URI("http://localhost:$port/v3/api-docs"))
            .header("X-Forwarded-Proto", "https")
            .header("X-Forwarded-Host", "dev.example.com")
            .build()

        val body = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString()).body()

        assertContains(body, "\"servers\":[{\"url\":\"https://dev.example.com\"")
    }

    @ParameterizedTest
    @ValueSource(strings = ["apple", "kakao"])
    fun `프록시가 https 로 받았다고 알리면 개발용 소셜 로그인의 콜백 주소가 포트 없는 https 다`(provider: String) {
        val request = HttpRequest.newBuilder(URI("http://localhost:$port/api/v1/dev/$provider/login"))
            .header("X-Forwarded-Proto", "https")
            .header("X-Forwarded-Host", "dev.example.com")
            .build()

        val response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.discarding())

        val location = URLDecoder.decode(response.headers().firstValue("Location").orElseThrow(), Charsets.UTF_8)
        assertContains(location, "&redirect_uri=https://dev.example.com/api/v1/dev/$provider/callback&")
    }
}
