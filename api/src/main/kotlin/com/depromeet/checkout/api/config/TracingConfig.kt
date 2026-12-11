package com.depromeet.checkout.api.config

import io.micrometer.observation.Observation
import io.micrometer.observation.ObservationPredicate
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.server.observation.ServerRequestObservationContext

/** 트레이스에 남기지 않을 구간을 정한다(docs/deployment.md 7절 "트레이스"). 켜고 끄는 설정은 application.yml 의 management.tracing 이다. */
@Configuration(proxyBeanMethods = false)
class TracingConfig {
    @Bean
    fun tracingNoiseFilter(): ObservationPredicate = TracingNoiseFilter()
}

/**
 * 사용자 요청 · 작업 처리와 상관없이 자주 생기는 구간을 뺀다. 빼지 않으면 트레이스 목록이 이것들로 찬다.
 * - 상태 확인 · 지표 수집 요청(`/actuator` 아래 경로): 서버 안 Alloy 가 30초마다 부른다.
 * - 예약 작업: 멈춘 답변 정리가 10초마다 돈다.
 * - 부모 구간 없이 돈 DB 쿼리 · 커넥션 · 메서드 호출(MethodTracingConfig): 워커 받기 루프, 기동 중 쿼리. 요청 · 작업 처리 안의 것은 부모 구간이 있어 그대로 남는다.
 * - 위에서 뺀 구간 안에서 생긴 구간(보안 필터, 예약 작업의 쿼리 등). Micrometer 는 뺀 구간 자리에 빈 구간을 현재 구간으로 두므로,
 *   부모가 빈 구간이면 함께 뺀다. 그러지 않으면 부모를 잃고 따로 트레이스로 남는다.
 */
class TracingNoiseFilter : ObservationPredicate {
    override fun test(name: String, context: Observation.Context): Boolean {
        val parent = context.parentObservation as? Observation
        return when {
            parent?.isNoop == true -> false
            name.startsWith(JDBC_PREFIX) || name == MethodTracingConfig.OBSERVATION_NAME -> parent != null
            name == SCHEDULED_TASK -> false
            context is ServerRequestObservationContext -> !isHealthCheck(context)
            else -> true
        }
    }

    private fun isHealthCheck(context: ServerRequestObservationContext): Boolean =
        context.carrier?.requestURI?.startsWith(ACTUATOR_PREFIX) == true

    companion object {
        private const val JDBC_PREFIX = "jdbc."
        private const val SCHEDULED_TASK = "tasks.scheduled.execution"
        private const val ACTUATOR_PREFIX = "/actuator"
    }
}
