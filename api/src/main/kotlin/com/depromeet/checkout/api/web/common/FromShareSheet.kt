package com.depromeet.checkout.api.web.common

import com.depromeet.checkout.core.auth.AccessTokenIssuer
import org.springframework.core.MethodParameter
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.web.bind.support.WebDataBinderFactory
import org.springframework.web.context.request.NativeWebRequest
import org.springframework.web.method.support.HandlerMethodArgumentResolver
import org.springframework.web.method.support.ModelAndViewContainer

/**
 * 컨트롤러 메서드의 Boolean 파라미터에 붙이면 앱 공유 시트의 요청인지를 넣는다. 지표를 나누는 데만 쓰고 권한 판단에는 쓰지 않는다.
 * 해석은 [FromShareSheetArgumentResolver] 가 한다.
 */
@Target(AnnotationTarget.VALUE_PARAMETER)
@Retention(AnnotationRetention.RUNTIME)
annotation class FromShareSheet

/** [FromShareSheet] 파라미터에 액세스 토큰의 공유 시트 표시를 넣는다. 토큰이 없으면 false 다. */
class FromShareSheetArgumentResolver : HandlerMethodArgumentResolver {
    override fun supportsParameter(parameter: MethodParameter): Boolean =
        parameter.hasParameterAnnotation(FromShareSheet::class.java)

    override fun resolveArgument(
        parameter: MethodParameter,
        mavContainer: ModelAndViewContainer?,
        webRequest: NativeWebRequest,
        binderFactory: WebDataBinderFactory?,
    ): Any {
        val authentication = SecurityContextHolder.getContext().authentication as? JwtAuthenticationToken
        return authentication?.isFromShareSheet() ?: false
    }
}

/** 앱 공유 시트용 액세스 토큰으로 온 요청인지. 표시가 없으면 웹이다. */
internal fun JwtAuthenticationToken.isFromShareSheet(): Boolean =
    token.claims[AccessTokenIssuer.SHARE_SESSION_CLAIM] == true
