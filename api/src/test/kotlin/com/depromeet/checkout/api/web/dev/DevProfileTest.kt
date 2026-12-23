package com.depromeet.checkout.api.web.dev

import org.junit.jupiter.api.Test
import org.springframework.context.annotation.ClassPathBeanDefinitionScanner
import org.springframework.context.support.GenericApplicationContext
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 개발용 패키지에 무엇을 더해도 운영에서는 하나도 등록되지 않아야 한다. */
class DevProfileTest {
    @Test
    fun `운영에서는 개발용 컨트롤러와 설정이 하나도 등록되지 않는다`() {
        assertEquals(emptyList(), devBeans("prod"))
        assertTrue(devBeans("dev").size >= 2)
    }

    private fun devBeans(profile: String): List<String> {
        val context = GenericApplicationContext().apply { environment.setActiveProfiles(profile) }
        ClassPathBeanDefinitionScanner(context).scan(DevProfileTest::class.java.packageName)
        return context.beanDefinitionNames.filterNot { it.startsWith("org.springframework.") }
    }
}
