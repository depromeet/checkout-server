package com.depromeet.checkout.api.config

import com.depromeet.checkout.core.item.ItemService
import com.depromeet.checkout.infra.storage.postgresql.PostgreSqlContainerConfiguration
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.observation.Observation
import io.micrometer.observation.ObservationRegistry
import io.opentelemetry.sdk.logs.export.LogRecordExporter
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.SpanProcessor
import io.opentelemetry.sdk.trace.data.SpanData
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor
import io.opentelemetry.sdk.trace.export.SpanExporter
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.springframework.aop.Advisor
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics
import org.springframework.boot.micrometer.tracing.test.autoconfigure.AutoConfigureTracing
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.test.context.TestPropertySource
import java.util.concurrent.TimeUnit
import javax.sql.DataSource
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 트레이싱은 운영에서만 켠다(TRACING_ENABLED). 켜면 구간을 OTLP 로 내보내고, DB 쿼리 구간은 TRACING_DB_ENABLED 로 따로 끈다.
 * 지표와 로그는 Prometheus · Loki 가 맡으므로 OTLP 로 내보내지 않는다.
 * 테스트는 기본으로 트레이싱 · 지표 내보내기를 끄므로, 실제 설정대로 보려고 @AutoConfigureTracing · @AutoConfigureMetrics 를 붙인다.
 */
@SpringBootTest(
    properties = [
        "SQS_QUEUE_URL=http://localhost:9324/000000000000/test",
        "SQS_REGION=ap-southeast-2",
        "WORKER_ENABLED=false",
        "SCHEDULER_ENABLED=false",
    ],
)
@AutoConfigureTracing
@AutoConfigureMetrics
@Import(PostgreSqlContainerConfiguration::class, TracingConfigTest.SpanCapture::class)
class TracingConfigTest {
    @TestConfiguration(proxyBeanMethods = false)
    class SpanCapture {
        // 빈으로 두지 않는다. SpanExporter 빈은 앱의 OTLP 내보내기와 한 처리기에 묶여, 받을 곳이 없을 때 OTLP 재시도에 함께 늦어진다.
        @Bean
        fun inMemorySpanProcessor(): SpanProcessor = SimpleSpanProcessor.create(spans)
    }

    @Autowired
    lateinit var context: ApplicationContext

    @Autowired
    lateinit var dataSource: DataSource

    // 앞선 테스트 · 기동 때 만든 구간이 늦게 내보내져 섞이지 않게, 남은 구간을 먼저 내보내고 비운다.
    @BeforeEach
    fun clearSpans() {
        flushSpans()
        spans.reset()
    }

    @Nested
    @DisplayName("기본값")
    inner class Default {
        @Test
        fun `트레이싱을 끈 채로 떠서 구간을 OTLP 로 내보내지 않는다`() {
            assertEquals(emptyList(), otlpSpanExporters())
        }

        @Test
        fun `메서드 구간을 만들지 않는다`() {
            assertTrue(context.getBeansOfType(Advisor::class.java).keys.none { it == "methodTracingAdvisor" })
        }

        @Test
        fun `DB 쿼리 구간을 만들지 않는다`() {
            val exported = queryInSpan("select 1")

            assertEquals(listOf("test-root"), exported.map { it.name })
        }

        @Test
        fun `지표와 로그를 OTLP 로 내보내지 않는다`() {
            assertOtlpMetricsAndLogsOff()
        }
    }

    @Nested
    @TestPropertySource(
        properties = [
            "TRACING_ENABLED=true",
            // 받을 곳이 없는 주소. 내보내기가 실패해도 앱은 떠야 한다.
            "management.opentelemetry.tracing.export.otlp.endpoint=http://localhost:1/v1/traces",
        ],
    )
    @DisplayName("켰을 때")
    inner class Enabled {
        @Test
        fun `받을 곳이 없어도 뜨고 OTLP 로 내보낼 준비를 한다`() {
            assertEquals(listOf("OtlpHttpSpanExporter"), otlpSpanExporters())
        }

        @Test
        fun `지표와 로그는 여전히 OTLP 로 내보내지 않는다`() {
            assertOtlpMetricsAndLogsOff()
        }

        @Test
        fun `서비스 · 저장소 메서드마다 구간이 생기고 쿼리는 그 아래에 남는다`() {
            val exported = inSpan { context.getBean(ItemService::class.java).summary(MISSING_MEMBER_ID) }

            val byName = exported.associateBy { it.name }
            val service = byName.getValue("ItemService.summary")
            val repository = byName.getValue("JpaSavedItemRepository.findCollectionSummary")
            assertEquals(byName.getValue("test-root").spanId, service.parentSpanId)
            assertEquals(service.spanId, repository.parentSpanId)
            assertTrue(
                exported.any {
                    it.parentSpanId == repository.spanId && it.name.startsWith("SELECT")
                },
                "쿼리 구간이 저장소 구간 아래에 없음",
            )
        }

        // 쿼리 문장은 그대로 남는다. 사용자 값은 늘 바인딩으로 넣어 문장에는 코드에 적은 상수만 있다.
        @Test
        fun `DB 쿼리마다 구간이 생기고 파라미터 값은 남지 않는다`() {
            val exported = queryInSpan("select ?::text", "param-value-7")

            val dbSpans = exported.filter { it.attributes.asMap().keys.any { key -> key.key == "db.query.text" } }
            assertEquals(
                listOf("select ?::text"),
                dbSpans.map {
                    it.attributes.asMap().entries.first { (key, _) ->
                        key.key ==
                            "db.query.text"
                    }.value
                },
            )
            assertFalse(attributeValues(exported).any { it.contains("param-value-7") }, "파라미터 값이 남음")
        }
    }

    @Nested
    @TestPropertySource(
        properties = [
            "TRACING_ENABLED=true",
            "TRACING_DB_ENABLED=false",
            "management.opentelemetry.tracing.export.otlp.endpoint=http://localhost:1/v1/traces",
        ],
    )
    @DisplayName("DB 구간만 끈 때")
    inner class DbSpansDisabled {
        @Test
        fun `요청 구간은 남고 DB 구간은 생기지 않는다`() {
            val exported = queryInSpan("select 1")

            assertEquals(listOf("test-root"), exported.map { it.name })
        }
    }

    private fun queryInSpan(sql: String, vararg args: Any): List<SpanData> = inSpan {
        dataSource.connection.use { connection ->
            connection.prepareStatement(sql).use { statement ->
                args.forEachIndexed { index, arg -> statement.setObject(index + 1, arg) }
                statement.executeQuery().use { it.next() }
            }
        }
    }

    // 앱에서 DB · 메서드 구간의 부모는 요청 · 작업 처리 구간(Observation)이다. 같은 방식으로 부모를 연다.
    private fun inSpan(block: () -> Unit): List<SpanData> {
        Observation.createNotStarted("test-root", context.getBean(ObservationRegistry::class.java)).observe(block)
        flushSpans()
        return spans.finishedSpanItems
    }

    private fun flushSpans() {
        context.getBeanProvider(SdkTracerProvider::class.java).ifAvailable { it.forceFlush().join(5, TimeUnit.SECONDS) }
    }

    private fun attributeValues(exported: List<SpanData>): List<String> = exported.flatMap { span ->
        span.attributes.asMap().values.map(Any::toString) +
            span.name
    }

    // 앱 설정이 만든 구간 내보내기
    private fun otlpSpanExporters(): List<String> =
        context.getBeansOfType(SpanExporter::class.java).values.map { it.javaClass.simpleName }

    private fun assertOtlpMetricsAndLogsOff() {
        val otlpMeterRegistries = context.getBeansOfType(MeterRegistry::class.java).values.filter {
            it.javaClass.simpleName.startsWith("Otlp")
        }
        assertTrue(otlpMeterRegistries.isEmpty(), "OTLP 지표 내보내기가 켜짐")
        assertTrue(context.getBeanNamesForType(LogRecordExporter::class.java).isEmpty(), "OTLP 로그 내보내기가 켜짐")
    }

    companion object {
        val spans: InMemorySpanExporter = InMemorySpanExporter.create()
        private const val MISSING_MEMBER_ID = 999_999L
    }
}
