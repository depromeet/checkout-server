package com.depromeet.checkout.api.web

import com.depromeet.checkout.infra.storage.postgresql.PostgreSqlContainerConfiguration
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 운영 Caddy 는 `/api/v1` 아래 경로와 상태 확인만 앱으로 넘기고 나머지는 404로 막는다(deploy/prod/Caddyfile).
 * 우리 컨트롤러의 경로가 `/api/v1` 밖으로 나가면 운영에서 정상 요청이 막히므로, 여기서 먼저 알린다.
 * `/api/v1` 밖에 API 가 꼭 필요하면 Caddyfile 의 허용 목록과 이 테스트를 같은 PR 에서 고친다.
 */
@SpringBootTest(
    properties = [
        "SQS_QUEUE_URL=http://localhost:9324/000000000000/test",
        "SQS_REGION=ap-southeast-2",
        "WORKER_ENABLED=false",
        "SCHEDULER_ENABLED=false",
    ],
)
@Import(PostgreSqlContainerConfiguration::class)
class ApiPathPrefixTest {
    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private lateinit var handlerMapping: RequestMappingHandlerMapping

    @Test
    fun `우리 컨트롤러의 경로는 모두 운영 Caddy 가 넘기는 api v1 아래에 있다`() {
        val paths = handlerMapping.handlerMethods
            .filter { (_, handler) -> handler.beanType.packageName.startsWith(OUR_PACKAGE) }
            .flatMap { (info, handler) -> info.patternValues.map { "$it (${handler.beanType.simpleName})" } }

        assertTrue(paths.isNotEmpty(), "우리 컨트롤러 경로를 하나도 찾지 못했다")
        assertEquals(emptyList(), paths.filterNot { it.startsWith(API_PREFIX) })
    }

    companion object {
        private const val OUR_PACKAGE = "com.depromeet.checkout"
        private const val API_PREFIX = "/api/v1/"
    }
}
