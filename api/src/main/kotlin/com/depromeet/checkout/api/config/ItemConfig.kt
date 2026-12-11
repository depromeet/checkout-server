package com.depromeet.checkout.api.config

import com.depromeet.checkout.core.item.ItemLimitSettings
import com.depromeet.checkout.core.item.ItemSearchSettings
import com.depromeet.checkout.core.item.ProcessingDeadline
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Duration

/**
 * 가져오기 하루 한도(item.limit.*), 채팅 검색 기준값(item.search.*), 정리 5분 마감(item.processing-deadline)을 core 의
 * [ItemLimitSettings], [ItemSearchSettings], [ProcessingDeadline] 으로 넘긴다.
 * 값은 application.yml 에 있다.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ItemLimitProperties::class, ItemSearchProperties::class)
class ItemConfig {
    @Bean
    fun itemLimitSettings(properties: ItemLimitProperties): ItemLimitSettings = ItemLimitSettings(
        saveDaily = properties.saveDaily,
        retryDaily = properties.retryDaily,
        reclassifyDaily = properties.reclassifyDaily,
    )

    @Bean
    fun itemSearchSettings(properties: ItemSearchProperties): ItemSearchSettings =
        ItemSearchSettings(minSimilarity = properties.minSimilarity)

    @Bean
    fun processingDeadline(@Value("\${item.processing-deadline}") limit: Duration): ProcessingDeadline =
        ProcessingDeadline(limit)
}

@ConfigurationProperties("item.limit")
data class ItemLimitProperties(
    /** 하루(한국 시간 자정 기준)에 새로 저장할 수 있는 개수. 지운 저장물도 센다. */
    val saveDaily: Int,
    /** 하루에 다시 정리할 수 있는 횟수. */
    val retryDaily: Int,
    /** 하루에 재분류할 수 있는 횟수. */
    val reclassifyDaily: Int,
)

@ConfigurationProperties("item.search")
data class ItemSearchProperties(
    /** 질문과의 코사인 유사도가 이 값을 넘는 저장물만 관련 저장물로 본다. */
    val minSimilarity: Double,
)
