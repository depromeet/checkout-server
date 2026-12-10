package com.depromeet.checkout.api.web.common

import com.depromeet.checkout.api.config.SecurityConfig
import org.junit.jupiter.api.Test
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider
import org.springframework.core.annotation.AnnotatedElementUtils
import org.springframework.core.type.filter.AnnotationTypeFilter
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.lang.reflect.Method
import kotlin.test.assertTrue

/**
 * 활성 회원 확인과 방문 기록은 [CurrentMemberIdArgumentResolver] 한 곳에서만 돈다.
 * 그래서 토큰 없이 부르는 인증 API 밖의 모든 컨트롤러 경로가 `@CurrentMemberId` 를 받는지 본다.
 * 받지 않는 경로를 더하면 탈퇴한 회원이 남은 액세스 토큰으로 부를 수 있게 되므로 여기서 걸린다.
 */
class CurrentMemberIdCoverageTest {
    @Test
    fun `인증 API 밖의 모든 컨트롤러 경로는 CurrentMemberId 를 받는다`() {
        val missing = handlers()
            .filterNot { it.isAuthApi() }
            .filterNot { it.method.parameters.any { p -> p.isAnnotationPresent(CurrentMemberId::class.java) } }
            .map { it.toString() }

        assertTrue(missing.isEmpty(), "@CurrentMemberId 가 없는 인증 경로: $missing")
    }

    @Test
    fun `검사가 컨트롤러 경로와 인증 API 를 실제로 찾는다`() {
        val handlers = handlers()

        assertTrue(handlers.any { !it.isAuthApi() }, "인증 경로를 찾지 못했다")
        assertTrue(handlers.any { it.isAuthApi() }, "인증 API 를 찾지 못했다")
    }

    private data class Handler(val method: Method, val httpMethods: List<String>, val paths: List<String>) {
        /** 인증 API 경로는 토큰을 읽지 않으므로 현재 사용자를 받을 수 없다. 한 경로라도 인증 API 가 아니면 인증 경로다. */
        fun isAuthApi(): Boolean = httpMethods.all { httpMethod ->
            paths.all { path -> SecurityConfig.authApi.matches(MockHttpServletRequest(httpMethod, path)) }
        }

        override fun toString() = "${method.declaringClass.simpleName}.${method.name} $httpMethods $paths"
    }

    private fun handlers(): List<Handler> {
        val scanner = ClassPathScanningCandidateComponentProvider(false).apply {
            addIncludeFilter(AnnotationTypeFilter(RestController::class.java))
        }
        // 테스트용 컨트롤러(AuthenticationTest.SampleController 등)는 이 테스트와 같은 출력 위치에 있다. 실제 컨트롤러만 본다.
        val testClasses = CurrentMemberIdCoverageTest::class.java.protectionDomain.codeSource.location
        return scanner.findCandidateComponents(CONTROLLER_PACKAGE)
            .map { Class.forName(it.beanClassName) }
            .filterNot { it.protectionDomain.codeSource.location == testClasses }
            .flatMap { type ->
                val prefixes = AnnotatedElementUtils.findMergedAnnotation(type, RequestMapping::class.java)
                    ?.path?.toList()?.ifEmpty { null } ?: listOf("")
                type.declaredMethods.mapNotNull { method ->
                    val mapping = AnnotatedElementUtils.findMergedAnnotation(method, RequestMapping::class.java)
                        ?: return@mapNotNull null
                    val paths = (mapping.path.toList().ifEmpty { listOf("") })
                        .flatMap { path -> prefixes.map { prefix -> prefix + path } }
                    // 메서드를 정하지 않은 매핑은 모든 메서드를 받는다. 인증 API 로 보지 않도록 GET 을 넣는다.
                    val httpMethods = mapping.method.map { it.name }.ifEmpty { listOf("GET") }
                    Handler(method, httpMethods, paths)
                }
            }
    }

    companion object {
        private const val CONTROLLER_PACKAGE = "com.depromeet.checkout.api.web"
    }
}
