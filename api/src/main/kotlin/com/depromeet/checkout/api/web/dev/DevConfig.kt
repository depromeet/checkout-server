package com.depromeet.checkout.api.web.dev

import io.swagger.v3.oas.models.tags.Tag
import org.springdoc.core.customizers.OpenApiCustomizer
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Profile
import org.springframework.core.annotation.Order
import org.springframework.http.HttpMethod
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher
import org.springframework.security.web.util.matcher.OrRequestMatcher

/** 개발용 API 의 보안과 Swagger 설정. 운영(prod)에서는 만들지 않는다. */
@Profile("!prod")
@Configuration(proxyBeanMethods = false)
class DevConfig {
    /** 토큰을 받으러 오는 경로만 토큰 없이 연다. 만료된 토큰이 붙어 와도 읽지 않는다. 그 밖의 개발용 경로는 SecurityConfig 를 따른다. */
    @Bean
    @Order(1)
    fun devSecurityFilterChain(http: HttpSecurity): SecurityFilterChain {
        val paths = PathPatternRequestMatcher.withDefaults()
        http
            .securityMatcher(
                OrRequestMatcher(
                    paths.matcher(HttpMethod.POST, "/api/v1/dev/tokens"),
                    paths.matcher(HttpMethod.GET, "/api/v1/dev/apple/login"),
                    paths.matcher(HttpMethod.GET, "/api/v1/dev/apple/callback"),
                    paths.matcher(HttpMethod.GET, "/api/v1/dev/kakao/login"),
                    paths.matcher(HttpMethod.GET, "/api/v1/dev/kakao/callback"),
                ),
            )
            .csrf { it.disable() }
            .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }
            .authorizeHttpRequests { it.anyRequest().permitAll() }
        return http.build()
    }

    /** 개발용 묶음을 Swagger 맨 위에 둔다. 화면은 문서의 tags 순서를 따른다. */
    @Bean
    fun devTagFirst(): OpenApiCustomizer = OpenApiCustomizer { openApi ->
        val dev = Tag().name(DEV_TAG).description(
            "운영에는 없다. 테스트 토큰을 발급하거나 [카카오 로그인](/api/v1/dev/kakao/login) · " +
                "[애플 로그인](/api/v1/dev/apple/login) 링크로 진짜 내 계정에 로그인한 뒤, " +
                "받은 accessToken 을 Authorize 에 넣는다.",
        )
        openApi.tags = listOf(dev) + openApi.tags.orEmpty().filter { it.name != DEV_TAG }
    }

    companion object {
        const val DEV_TAG = "개발용"
    }
}
