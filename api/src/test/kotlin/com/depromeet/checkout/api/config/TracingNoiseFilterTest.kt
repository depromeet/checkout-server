package com.depromeet.checkout.api.config

import io.micrometer.observation.Observation
import io.micrometer.observation.ObservationHandler
import io.micrometer.observation.ObservationRegistry
import org.junit.jupiter.api.Test
import org.springframework.http.server.observation.ServerRequestObservationContext
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TracingNoiseFilterTest {
    private val registry = ObservationRegistry.create().apply {
        observationConfig()
            .observationPredicate(TracingNoiseFilter())
            .observationHandler(
                object : ObservationHandler<Observation.Context> {
                    override fun supportsContext(context: Observation.Context) = true
                },
            )
    }

    @Test
    fun `요청이나 작업 안에서 돈 DB 쿼리는 남긴다`() {
        val request = Observation.start("http.server.requests", registry)

        val query = request.openScope().use { Observation.start("jdbc.query", registry) }

        assertFalse(query.isNoop)
    }

    // 워커 받기 루프 · 기동 중 쿼리처럼 요청 밖에서 돈 쿼리가 트레이스 하나씩을 차지하지 않게 한다.
    @Test
    fun `부모 구간 없이 돈 DB 쿼리와 커넥션은 남기지 않는다`() {
        assertTrue(Observation.start("jdbc.query", registry).isNoop)
        assertTrue(Observation.start("jdbc.connection", registry).isNoop)
    }

    // 뺀 구간 안에서는 Micrometer 가 빈 구간을 현재 구간으로 둔다. 그 안의 쿼리가 부모 없는 트레이스로 남으면 안 된다.
    @Test
    fun `뺀 예약 작업 안에서 돈 DB 쿼리는 남기지 않는다`() {
        val task = Observation.start("tasks.scheduled.execution", registry)

        val query = task.openScope().use { Observation.start("jdbc.query", registry) }

        assertTrue(query.isNoop)
    }

    // 서버 안 Alloy 가 30초마다 상태 확인 두 번, 지표 수집 한 번을 부른다.
    @Test
    fun `상태 확인 · 지표 수집 요청은 남기지 않고 API 요청은 남긴다`() {
        assertTrue(serverRequest("/actuator/health").isNoop)
        assertTrue(serverRequest("/actuator/prometheus").isNoop)
        assertFalse(serverRequest("/api/v1/items").isNoop)
    }

    // 상태 확인 요청 안의 보안 필터 구간이 따로 트레이스로 남지 않게 한다.
    @Test
    fun `뺀 구간 안에서 생긴 구간은 남기지 않는다`() {
        val health = serverRequest("/actuator/health")

        val security = health.openScope().use { Observation.start("spring.security.filterchains", registry) }

        assertTrue(security.isNoop)
    }

    // 워커 받기 루프처럼 요청 · 작업 구간 밖에서 부른 서비스 메서드가 트레이스 하나씩을 차지하지 않게 한다.
    @Test
    fun `메서드 구간은 요청이나 작업 안에서만 남긴다`() {
        val request = Observation.start("http.server.requests", registry)

        val inRequest = request.openScope().use { Observation.start(MethodTracingConfig.OBSERVATION_NAME, registry) }

        assertFalse(inRequest.isNoop)
        assertTrue(Observation.start(MethodTracingConfig.OBSERVATION_NAME, registry).isNoop)
    }

    // 멈춘 답변 정리는 10초마다 돈다. 예약 작업은 트레이스로 보지 않는다.
    @Test
    fun `예약 작업은 남기지 않는다`() {
        assertTrue(Observation.start("tasks.scheduled.execution", registry).isNoop)
    }

    private fun serverRequest(path: String): Observation = Observation.start(
        "http.server.requests",
        { ServerRequestObservationContext(MockHttpServletRequest("GET", path), MockHttpServletResponse()) },
        registry,
    )
}
