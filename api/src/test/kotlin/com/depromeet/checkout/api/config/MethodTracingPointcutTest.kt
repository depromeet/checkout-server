package com.depromeet.checkout.api.config

import com.depromeet.checkout.core.item.ItemService
import com.depromeet.checkout.infra.external.item.GuavaRegistrableDomains
import com.depromeet.checkout.infra.external.llm.LlmClientConfiguration
import com.depromeet.checkout.infra.storage.postgresql.item.JpaSavedItemRepository
import org.junit.jupiter.api.Test
import org.springframework.aop.support.AopUtils
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MethodTracingPointcutTest {
    @Test
    fun `core 서비스와 infra 저장소를 감싼다`() {
        assertTrue(AopUtils.canApply(MethodTracingPointcut, ItemService::class.java))
        assertTrue(AopUtils.canApply(MethodTracingPointcut, JpaSavedItemRepository::class.java))
    }

    // 저장물 목록에서 항목마다 불려 요청 하나에 구간이 백 개 넘게 생겼다.
    @Test
    fun `항목마다 불리는 계산 빈은 감싸지 않는다`() {
        assertFalse(AopUtils.canApply(MethodTracingPointcut, GuavaRegistrableDomains::class.java))
    }

    @Test
    fun `설정 클래스와 core · infra 밖의 클래스는 감싸지 않는다`() {
        assertFalse(AopUtils.canApply(MethodTracingPointcut, LlmClientConfiguration::class.java))
        assertFalse(AopUtils.canApply(MethodTracingPointcut, MethodTracingConfig::class.java))
    }

    @Test
    fun `Object 메서드와 Kotlin 이 만든 메서드는 감싸지 않는다`() {
        assertFalse(MethodTracingPointcut.matches(Any::class.java.getMethod("toString"), ItemService::class.java))
        assertTrue(
            ItemService::class.java.methods.filter { it.name == "summary" }
                .all { MethodTracingPointcut.matches(it, ItemService::class.java) },
        )
    }
}
