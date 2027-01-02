package com.depromeet.checkout.api.config

import com.depromeet.checkout.api.web.common.ActiveMemberFilter
import com.depromeet.checkout.api.web.common.AuthenticationErrorEntryPoint
import com.depromeet.checkout.core.member.MemberStatusService
import com.depromeet.checkout.core.metric.UserActiveService
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpMethod
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher
import org.springframework.security.web.util.matcher.OrRequestMatcher
import org.springframework.web.servlet.HandlerExceptionResolver

/**
 * 요청 인증. 무상태 JWT(Authorization: Bearer)만 쓰고 세션·CSRF·폼 로그인은 끈다.
 * 토큰 검증은 infra(security/jwt)가 만든 JwtDecoder 빈으로 한다. 인증 실패 응답은 [AuthenticationErrorEntryPoint] 가 만든다.
 * 토큰 검증 뒤에 [ActiveMemberFilter] 를 두어, 인증된 모든 요청에서 탈퇴했거나 없는 회원을 401 로 거절한다.
 */
@Configuration(proxyBeanMethods = false)
class SecurityConfig {
    @Bean
    fun securityFilterChain(
        http: HttpSecurity,
        entryPoint: AuthenticationErrorEntryPoint,
        memberStatusService: MemberStatusService,
        userActiveService: UserActiveService,
        @Qualifier("handlerExceptionResolver") exceptionResolver: HandlerExceptionResolver,
    ): SecurityFilterChain {
        val activeMemberFilter = ActiveMemberFilter(
            memberStatusService,
            userActiveService,
            exceptionResolver,
            skip = tokenlessPaths,
        )
        http
            .csrf { it.disable() }
            .formLogin { it.disable() }
            .httpBasic { it.disable() }
            .logout { it.disable() }
            .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }
            .authorizeHttpRequests {
                it.requestMatchers(*PUBLIC_PATHS).permitAll()
                it.requestMatchers(authApi).permitAll()
                it.anyRequest().authenticated()
            }
            .oauth2ResourceServer {
                it.jwt { }
                it.bearerTokenResolver(bearerTokenResolver())
                it.authenticationEntryPoint(entryPoint)
            }
            .exceptionHandling { it.authenticationEntryPoint(entryPoint) }
            .addFilterAfter(activeMemberFilter, BearerTokenAuthenticationFilter::class.java)
        return http.build()
    }

    /**
     * 인증 API(로그인·애플 서버 알림·재발급·공유 시트 세션 발급·로그아웃)에서는 Authorization 헤더를 읽지 않는다.
     * 읽으면 웹이 만료된 액세스 토큰을 붙인 채 재발급을 부를 때 그 토큰 때문에 401 이 나서 재발급할 수 없다.
     */
    private fun bearerTokenResolver(): BearerTokenResolver {
        val default = DefaultBearerTokenResolver()
        return BearerTokenResolver { request -> if (authApi.matches(request)) null else default.resolve(request) }
    }

    companion object {
        /**
         * 토큰 없이 부르는 경로. Swagger 는 prod 에서 꺼져 있다.
         * 앱 지표(`/actuator/prometheus`)는 운영(prod 프로필)과 개발 서버(Compose 환경변수)에서만 열고, 서버 안 Alloy 만 읽는다.
         * 바깥 요청은 각 서버의 Caddy 가 막는다(deploy/prod/Caddyfile, deploy/Caddyfile).
         */
        private val PUBLIC_PATHS = arrayOf(
            "/actuator/health",
            "/actuator/health/**",
            "/actuator/prometheus",
            "/swagger-ui.html",
            "/swagger-ui/**",
            "/v3/api-docs/**",
            "/error",
        )

        private val authApi = PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/v1/auth/**")

        /** 회원 확인을 건너뛰는 경로: 인증 API 와 토큰 없이 여는 경로. 헬스 체크 등에 토큰이 붙어 와도 DB 를 읽지 않는다. */
        private val tokenlessPaths = OrRequestMatcher(
            listOf(authApi) + PUBLIC_PATHS.map { PathPatternRequestMatcher.withDefaults().matcher(it) },
        )
    }
}
