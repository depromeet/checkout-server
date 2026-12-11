package com.depromeet.checkout.api.config

import com.depromeet.checkout.infra.storage.postgresql.PostgreSqlContainerConfiguration
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Import
import org.springframework.test.context.TestPropertySource
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.test.assertContains
import kotlin.test.assertEquals

/**
 * 앱 지표(`/actuator/prometheus`)는 운영에서만 연다(application-prod.yml). 서버 안 Alloy 가 읽고, Caddy 는 바깥으로 넘기지 않는다.
 * 테스트는 기본으로 지표 내보내기를 끄므로, 실제 설정대로 보려고 @AutoConfigureMetrics 를 붙인다.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "SQS_QUEUE_URL=http://localhost:9324/000000000000/test",
        "SQS_REGION=ap-southeast-2",
        "WORKER_ENABLED=false",
        "SCHEDULER_ENABLED=false",
    ],
)
@AutoConfigureMetrics
@Import(PostgreSqlContainerConfiguration::class)
class AppMetricsTest {
    @LocalServerPort
    private var port: Int = 0

    private fun get(path: String): HttpResponse<String> = HttpClient.newHttpClient().send(
        HttpRequest.newBuilder(URI("http://localhost:$port$path")).build(),
        HttpResponse.BodyHandlers.ofString(),
    )

    @Nested
    @DisplayName("기본값")
    inner class Default {
        @Test
        fun `지표를 열지 않는다`() {
            assertEquals(404, get("/actuator/prometheus").statusCode())
        }
    }

    @Nested
    @TestPropertySource(properties = ["management.endpoints.web.exposure.include=health,prometheus"])
    @DisplayName("운영처럼 열었을 때")
    inner class Exposed {
        @Test
        fun `DB 커넥션 풀과 JVM 힙 지표를 Prometheus 형식으로 낸다`() {
            val response = get("/actuator/prometheus")

            assertEquals(200, response.statusCode())
            assertContains(response.body(), "hikaricp_connections_active{")
            assertContains(response.body(), "hikaricp_connections_max{")
            assertContains(response.body(), "hikaricp_connections_pending{")
            assertContains(response.body(), "jvm_memory_used_bytes{area=\"heap\"")
        }
    }

    @Nested
    @TestPropertySource(
        properties = [
            "management.endpoints.web.exposure.include=health,prometheus",
            "TRACING_ENABLED=true",
            "management.opentelemetry.tracing.export.otlp.endpoint=http://localhost:1/v1/traces",
        ],
    )
    @DisplayName("트레이싱을 켰을 때")
    inner class WithTracing {
        @Test
        fun `DataSource 를 감싸도 커넥션 풀 지표가 나온다`() {
            // DB 쿼리 구간(datasource-micrometer)이 DataSource 를 감싼다. 감싼 뒤에도 Hikari 지표가 붙어야 한다.
            assertContains(get("/actuator/prometheus").body(), "hikaricp_connections_max{")
        }
    }
}
