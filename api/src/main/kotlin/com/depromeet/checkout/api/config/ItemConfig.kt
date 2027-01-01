package com.depromeet.checkout.api.config

import com.depromeet.checkout.core.image.ImageUploadMemory
import com.depromeet.checkout.core.item.ItemLimitSettings
import com.depromeet.checkout.core.item.ItemSearchSettings
import com.depromeet.checkout.core.item.ProcessingDeadline
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.util.unit.DataSize
import java.time.Duration

/**
 * 가져오기 한도(item.limit.*), 채팅 검색 기준값(item.search.*), 정리 마감(item.processing-deadline, item.processing-start-deadline), 이미지 올리기가 쓰는
 * 메모리(item.image.upload-*)를 core 의 [ItemLimitSettings], [ItemSearchSettings], [ProcessingDeadline], [ImageUploadMemory] 로 넘긴다.
 * 값은 application.yml 에 있다.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ItemLimitProperties::class, ItemSearchProperties::class)
class ItemConfig {
    @Bean
    fun itemLimitSettings(
        properties: ItemLimitProperties,
        @Value("\${item.image.enabled}") imageEnabled: Boolean,
    ): ItemLimitSettings = ItemLimitSettings(
        linkWeekly = properties.linkWeekly,
        retryDaily = properties.retryDaily,
        reclassifyDaily = properties.reclassifyDaily,
        imageWeekly = properties.imageWeekly,
        imageBatch = if (imageEnabled) properties.imageBatch else 0,
    )

    @Bean
    fun itemSearchSettings(properties: ItemSearchProperties): ItemSearchSettings =
        ItemSearchSettings(minSimilarity = properties.minSimilarity)

    @Bean
    fun processingDeadline(
        @Value("\${item.processing-deadline}") limit: Duration,
        @Value("\${item.processing-start-deadline}") startLimit: Duration,
    ): ProcessingDeadline = ProcessingDeadline(limit, startLimit)

    @Bean
    fun imageUploadMemory(
        @Value("\${item.image.upload-memory}") limit: DataSize,
        @Value("\${item.image.upload-wait}") waitAtMost: Duration,
    ): ImageUploadMemory = ImageUploadMemory(Math.toIntExact(limit.toBytes()), waitAtMost)
}

@ConfigurationProperties("item.limit")
data class ItemLimitProperties(
    /** 일주일(한국 시간 월요일 00:00 기준)에 새로 저장할 수 있는 링크 수. 지운 저장물도 센다. */
    val linkWeekly: Int,
    /** 하루에 다시 정리할 수 있는 횟수. */
    val retryDaily: Int,
    /** 하루에 메모를 써서 분류할 수 있는 횟수. */
    val reclassifyDaily: Int,
    /** 일주일(한국 시간 월요일 00:00 기준)에 담을 수 있는 이미지 수. 지운 저장물도 센다. */
    val imageWeekly: Int,
    /** 한 번에 담을 수 있는 이미지 수. */
    val imageBatch: Int,
)

@ConfigurationProperties("item.search")
data class ItemSearchProperties(
    /** 질문과의 코사인 유사도가 이 값을 넘는 저장물만 관련 저장물로 본다. */
    val minSimilarity: Double,
)
