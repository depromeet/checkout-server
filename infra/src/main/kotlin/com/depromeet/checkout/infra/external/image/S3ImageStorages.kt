package com.depromeet.checkout.infra.external.image

import com.depromeet.checkout.core.image.ImageStorage
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.http.apache5.Apache5HttpClient
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.s3.S3Client
import java.net.URI
import java.time.Clock
import java.time.Duration

/** S3 이미지 저장소를 만든다. */
object S3ImageStorages {
    private val CONNECT_TIMEOUT: Duration = Duration.ofSeconds(5)
    private val ATTEMPT_TIMEOUT: Duration = Duration.ofSeconds(10)

    /**
     * [endpoint] 가 있으면 그 주소의 S3 호환 서버(로컬 · 테스트의 S3Mock)에 가짜 키로 붙는다.
     * 없으면 AWS S3 에 붙고, 자격 증명은 AWS SDK 기본 순서(환경변수, 인스턴스 역할 등)로 찾는다.
     */
    fun create(bucket: String, region: String, endpoint: URI?, clock: Clock): ImageStorage {
        val credentials = if (endpoint == null) {
            DefaultCredentialsProvider.builder().build()
        } else {
            StaticCredentialsProvider.create(AwsBasicCredentials.create("test", "test"))
        }
        val s3 = S3Client.builder()
            .region(Region.of(region))
            .credentialsProvider(credentials)
            .httpClientBuilder(
                Apache5HttpClient.builder().connectionTimeout(CONNECT_TIMEOUT).socketTimeout(ATTEMPT_TIMEOUT),
            )
            .overrideConfiguration { it.apiCallAttemptTimeout(ATTEMPT_TIMEOUT) }
            .apply { if (endpoint != null) endpointOverride(endpoint).forcePathStyle(true) }
            .build()
        return S3ImageStorage(s3, bucket, S3ImageUrlSigner(Region.of(region), credentials), clock)
    }
}
