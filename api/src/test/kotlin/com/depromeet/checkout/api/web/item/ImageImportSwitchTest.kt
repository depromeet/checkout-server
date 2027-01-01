package com.depromeet.checkout.api.web.item

import com.depromeet.checkout.api.config.ItemConfig
import com.depromeet.checkout.core.item.ItemLimitSettings
import com.depromeet.checkout.core.item.ItemService
import com.depromeet.checkout.core.item.itemService
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.boot.convert.ApplicationConversionService
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import java.util.function.Supplier
import kotlin.test.assertEquals

/**
 * 이미지 API 는 `ITEM_IMAGE_ENABLED` 로 켜야만 열린다. 이미지 저장물을 읽지 못하는 앱으로 되돌릴 수 있는 동안 열리면 안 된다.
 * 로컬 프로필은 켜 두므로 서버 프로필의 실제 설정 파일로 본다.
 */
class ImageImportSwitchTest {
    @ParameterizedTest
    @ValueSource(strings = ["dev", "prod"])
    fun `서버에서는 설정으로 켜지 않으면 이미지 API 가 없다`(profile: String) {
        assertEquals(0, controllers("spring.profiles.active=$profile"))
        assertEquals(1, controllers("spring.profiles.active=$profile", "ITEM_IMAGE_ENABLED=true"))
    }

    @ParameterizedTest
    @ValueSource(strings = ["dev", "prod"])
    fun `서버에서는 설정으로 켜지 않으면 이미지를 한 번에 담을 수 없다`(profile: String) {
        assertEquals(0, imageBatch("spring.profiles.active=$profile"))
        assertEquals(20, imageBatch("spring.profiles.active=$profile", "ITEM_IMAGE_ENABLED=true"))
    }

    private fun imageBatch(vararg properties: String): Int {
        var max = -1
        ApplicationContextRunner()
            .withInitializer(ConfigDataApplicationContextInitializer())
            // 앱처럼 `160MB` · `PT5M` 을 크기와 시간으로 읽는다.
            .withInitializer { it.beanFactory.conversionService = ApplicationConversionService.getSharedInstance() }
            .withPropertyValues(*properties)
            .withUserConfiguration(ItemConfig::class.java)
            .run { max = it.getBean(ItemLimitSettings::class.java).imageBatch }
        return max
    }

    private fun controllers(vararg properties: String): Int {
        var count = -1
        ApplicationContextRunner()
            .withInitializer(ConfigDataApplicationContextInitializer())
            .withPropertyValues(*properties)
            .withBean(ItemService::class.java, Supplier { itemService() })
            .withUserConfiguration(ImageImportController::class.java)
            .run { count = it.getBeanNamesForType(ImageImportController::class.java).size }
        return count
    }
}
