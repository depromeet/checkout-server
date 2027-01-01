package com.depromeet.checkout.api.config

import com.depromeet.checkout.api.web.common.CurrentMemberIdArgumentResolver
import com.depromeet.checkout.api.web.common.FromShareSheetArgumentResolver
import org.springframework.context.annotation.Configuration
import org.springframework.web.method.support.HandlerMethodArgumentResolver
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer

@Configuration(proxyBeanMethods = false)
class WebConfig : WebMvcConfigurer {
    override fun addArgumentResolvers(resolvers: MutableList<HandlerMethodArgumentResolver>) {
        resolvers.add(CurrentMemberIdArgumentResolver())
        resolvers.add(FromShareSheetArgumentResolver())
    }
}
