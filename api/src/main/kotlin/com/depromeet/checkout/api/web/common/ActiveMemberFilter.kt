package com.depromeet.checkout.api.web.common

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.member.AuthError
import com.depromeet.checkout.core.member.MemberStatusService
import com.depromeet.checkout.core.metric.UserActiveService
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.security.web.util.matcher.RequestMatcher
import org.springframework.web.filter.OncePerRequestFilter
import org.springframework.web.servlet.HandlerExceptionResolver

/**
 * 액세스 토큰으로 인증된 모든 요청에서 활성 회원인지 확인한다([MemberStatusService.requireActive]).
 * 탈퇴했거나 없는 회원이면 유효한 액세스 토큰이어도 401 `AUTH_UNAUTHORIZED` 다. 컨트롤러가 현재 사용자를 받는지와 상관없이 돈다.
 * 확인을 지난 요청은 방문 기록에 넘긴다([UserActiveService.record]). 셀지 말지와 하루 한 번은 방문 기록이 정하고, 남기지 못해도 요청은 그대로 간다.
 *
 * 토큰 검증(BearerTokenAuthenticationFilter) 뒤에 둔다. 토큰이 없거나 읽지 않는 경로([skip], 인증 API 와 토큰 없이 여는 경로)는 건너뛴다.
 * 여기서 난 예외는 [exceptionResolver] 에 넘겨 컨트롤러의 예외와 같은 응답 형식 · 로그 규칙([GlobalExceptionHandler])을 따른다.
 *
 * 빈으로 등록하지 않는다. 빈으로 두면 Spring Boot 가 서블릿 필터로도 등록해 요청마다 두 번 돈다.
 */
class ActiveMemberFilter(
    private val memberStatusService: MemberStatusService,
    private val userActiveService: UserActiveService,
    private val exceptionResolver: HandlerExceptionResolver,
    private val skip: RequestMatcher,
) : OncePerRequestFilter() {
    override fun shouldNotFilter(request: HttpServletRequest): Boolean = skip.matches(request)

    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        val authentication = SecurityContextHolder.getContext().authentication as? JwtAuthenticationToken
        if (authentication != null) {
            try {
                val memberId = authentication.token.subject?.toLongOrNull()
                    ?: throw AppException(AuthError.AUTH_UNAUTHORIZED, "토큰에 회원 번호가 없다")
                userActiveService.record(memberStatusService.requireActive(memberId), authentication.isFromShareSheet())
            } catch (e: Exception) {
                exceptionResolver.resolveException(request, response, null, e) ?: throw e
                return
            }
        }
        chain.doFilter(request, response)
    }
}
