package com.depromeet.checkout.infra.external.image

import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider
import software.amazon.awssdk.http.SdkHttpMethod
import software.amazon.awssdk.http.SdkHttpRequest
import software.amazon.awssdk.http.auth.aws.signer.AwsV4FamilyHttpSigner
import software.amazon.awssdk.http.auth.aws.signer.AwsV4HttpSigner
import software.amazon.awssdk.http.auth.spi.signer.HttpSigner
import software.amazon.awssdk.regions.Region
import java.net.URI
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

/**
 * S3 파일을 읽는 주소에 서명한다(presigned URL).
 * SDK 의 `S3Presigner` 는 서명 시각을 정할 수 없어 부를 때마다 주소가 달라진다. 그래서 시각을 받는 서명기를 직접 쓴다.
 */
internal class S3ImageUrlSigner(private val region: Region, private val credentials: AwsCredentialsProvider) {
    private val signer = AwsV4HttpSigner.create()

    /** 같은 [url] · [signedAt] · [validFor] 와 같은 키면 같은 주소가 나온다. */
    fun sign(url: URI, signedAt: Instant, validFor: Duration): URI = signer.sign { request ->
        request.identity(credentials.resolveCredentials())
            .request(SdkHttpRequest.builder().method(SdkHttpMethod.GET).uri(url).build())
            .putProperty(AwsV4FamilyHttpSigner.SERVICE_SIGNING_NAME, "s3")
            .putProperty(AwsV4HttpSigner.REGION_NAME, region.id())
            .putProperty(AwsV4FamilyHttpSigner.AUTH_LOCATION, AwsV4FamilyHttpSigner.AuthLocation.QUERY_STRING)
            .putProperty(AwsV4FamilyHttpSigner.EXPIRATION_DURATION, validFor)
            .putProperty(HttpSigner.SIGNING_CLOCK, Clock.fixed(signedAt, ZoneOffset.UTC))
            // S3 는 경로를 한 번만 인코딩하고, 주소로 받는 요청의 본문은 서명하지 않는다.
            .putProperty(AwsV4FamilyHttpSigner.DOUBLE_URL_ENCODE, false)
            .putProperty(AwsV4FamilyHttpSigner.NORMALIZE_PATH, false)
            .putProperty(AwsV4FamilyHttpSigner.PAYLOAD_SIGNING_ENABLED, false)
    }.request().uri
}
