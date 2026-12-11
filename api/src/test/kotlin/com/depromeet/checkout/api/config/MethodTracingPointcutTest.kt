package com.depromeet.checkout.api.config

import com.depromeet.checkout.core.item.ItemService
import com.depromeet.checkout.infra.external.item.GuavaRegistrableDomains
import com.depromeet.checkout.infra.external.llm.LlmClientConfiguration
import com.depromeet.checkout.infra.storage.postgresql.item.JpaSavedItemRepository
import org.junit.jupiter.api.Test
import org.springframework.aop.support.AopUtils
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider
import org.springframework.context.annotation.Configuration
import org.springframework.core.type.filter.AnnotationTypeFilter
import org.springframework.stereotype.Component
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MethodTracingPointcutTest {
    private val pointcut = MethodTracingPointcut()

    // 테스트 안의 클래스로 고르기 규칙을 본다. 이 파일의 패키지를 감쌀 대상 패키지로 둔다.
    private val fixturePointcut = MethodTracingPointcut(
        packages = listOf(
            MethodTracingPointcutTest::class.java.packageName + ".",
        ),
    )

    @Test
    fun `core 서비스와 infra 저장소를 감싼다`() {
        assertTrue(AopUtils.canApply(pointcut, ItemService::class.java))
        assertTrue(AopUtils.canApply(pointcut, JpaSavedItemRepository::class.java))
    }

    // 고르기 규칙(열린 클래스, final 메서드 없음)이 실제 서비스 · 저장소 · 컴포넌트를 빠뜨리지 않는지 본다.
    @Test
    fun `core · infra 의 서비스 · 저장소 · 컴포넌트는 빼기로 한 것 말고 모두 감싼다`() {
        val scanner = ClassPathScanningCandidateComponentProvider(false).apply {
            addIncludeFilter(AnnotationTypeFilter(Component::class.java))
            addExcludeFilter(AnnotationTypeFilter(Configuration::class.java))
        }
        val components = listOf("com.depromeet.checkout.core", "com.depromeet.checkout.infra")
            .flatMap { scanner.findCandidateComponents(it) }
            .map { Class.forName(it.beanClassName) }
            .filter { it != GuavaRegistrableDomains::class.java }

        assertTrue(components.size >= 20, "찾은 컴포넌트가 너무 적음: ${components.size}")
        assertEquals(emptyList(), components.filterNot { AopUtils.canApply(pointcut, it) }.map { it.name })
    }

    // 저장물 목록에서 항목마다 불려 요청 하나에 구간이 백 개 넘게 생겼다.
    @Test
    fun `항목마다 불리는 계산 빈은 감싸지 않는다`() {
        assertFalse(AopUtils.canApply(pointcut, GuavaRegistrableDomains::class.java))
    }

    @Test
    fun `설정 클래스는 감싸지 않는다`() {
        assertFalse(AopUtils.canApply(pointcut, LlmClientConfiguration::class.java))
    }

    @Test
    fun `core · infra 밖의 클래스는 감싸지 않는다`() {
        assertFalse(AopUtils.canApply(pointcut, TracedFixture::class.java))
    }

    // 프록시가 final 메서드를 가로채지 못해, 그 메서드는 주입받은 필드가 빈 프록시 객체에서 돈다.
    @Test
    fun `물려받은 public final 메서드가 있는 클래스는 감싸지 않는다`() {
        assertTrue(AopUtils.canApply(fixturePointcut, TracedFixture::class.java))
        assertFalse(AopUtils.canApply(fixturePointcut, InheritsFinalMethod::class.java))
    }

    @Test
    fun `public 메서드는 감싼다`() {
        assertTrue(
            fixturePointcut.matches(
                TracedFixture::class.java.getMethod("work", String::class.java),
                TracedFixture::class.java,
            ),
        )
    }

    @Test
    fun `Object 메서드는 감싸지 않는다`() {
        assertFalse(fixturePointcut.matches(Any::class.java.getMethod("toString"), TracedFixture::class.java))
    }

    // 기본값 인자를 채우는 `work$default`, internal 메서드의 바뀐 이름(`helper$api`) 같은 것이다.
    @Test
    fun `Kotlin 이 만든 메서드는 감싸지 않는다`() {
        val generated = TracedFixture::class.java.declaredMethods.filter { '$' in it.name }

        assertTrue(generated.size >= 2, "Kotlin 이 만든 메서드가 없음: $generated")
        assertTrue(generated.none { fixturePointcut.matches(it, TracedFixture::class.java) })
    }
}

open class TracedFixture {
    open fun work(value: String = "default"): String = value

    internal open fun helper(): String = "helper"
}

abstract class FinalMethodBase {
    fun inherited(): String = "inherited"
}

open class InheritsFinalMethod : FinalMethodBase()
