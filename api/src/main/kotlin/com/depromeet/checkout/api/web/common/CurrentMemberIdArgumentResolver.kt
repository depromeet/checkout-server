package com.depromeet.checkout.api.web.common

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.member.AuthError
import com.depromeet.checkout.core.member.MemberStatusService
import com.depromeet.checkout.core.metric.UserActiveService
import org.springframework.core.MethodParameter
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.web.bind.support.WebDataBinderFactory
import org.springframework.web.context.request.NativeWebRequest
import org.springframework.web.method.support.HandlerMethodArgumentResolver
import org.springframework.web.method.support.ModelAndViewContainer

/**
 * [CurrentMemberId] 파라미터에 액세스 토큰의 회원 번호(sub)를 넣는다. "현재 사용자" 해석은 이곳 한 곳에서 한다.
 * 넣기 전에 활성 회원인지 항상 확인한다([MemberStatusService.requireActive]). 탈퇴한 회원은 남은 액세스 토큰으로도 부를 수 없다.
 * 확인을 지난 요청은 방문 기록에 넘긴다([UserActiveService.record]). 셀지 말지와 하루 한 번은 방문 기록이 정하고, 남기지 못해도 요청은 그대로 간다.
 */
class CurrentMemberIdArgumentResolver(
    private val memberStatusService: MemberStatusService,
    private val userActiveService: UserActiveService,
) : HandlerMethodArgumentResolver {
    override fun supportsParameter(parameter: MethodParameter): Boolean =
        parameter.hasParameterAnnotation(CurrentMemberId::class.java)

    override fun resolveArgument(
        parameter: MethodParameter,
        mavContainer: ModelAndViewContainer?,
        webRequest: NativeWebRequest,
        binderFactory: WebDataBinderFactory?,
    ): Any {
        // 인증 없이 열어 둔 경로(인증 API 등)에서 쓰면 토큰이 없다.
        val authentication = SecurityContextHolder.getContext().authentication as? JwtAuthenticationToken
        val memberId = authentication?.token?.subject?.toLongOrNull()
            ?: throw AppException(AuthError.AUTH_UNAUTHORIZED, "현재 사용자 없음: ${webRequest.getDescription(false)}")
        userActiveService.record(memberStatusService.requireActive(memberId))
        return memberId
    }
}
