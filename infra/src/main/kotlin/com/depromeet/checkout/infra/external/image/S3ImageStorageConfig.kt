package com.depromeet.checkout.infra.external.image

import com.depromeet.checkout.core.image.ImageStorage
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.net.URI
import java.time.Clock

/** S3 이미지 저장소. 값은 api 의 application.yml(`image.storage.*`)에 있다. */
@Configuration(proxyBeanMethods = false)
class S3ImageStorageConfig {
    @Bean
    fun imageStorage(
        @Value("\${image.storage.bucket}") bucket: String,
        @Value("\${image.storage.region}") region: String,
        @Value("\${image.storage.endpoint}") endpoint: String,
        clock: Clock,
    ): ImageStorage = S3ImageStorages.create(bucket, region, endpoint.takeIf { it.isNotBlank() }?.let(::URI), clock)
}
