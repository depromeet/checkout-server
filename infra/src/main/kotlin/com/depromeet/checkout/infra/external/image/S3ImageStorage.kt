package com.depromeet.checkout.infra.external.image

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.common.error.causeName
import com.depromeet.checkout.core.image.ImageError
import com.depromeet.checkout.core.image.ImageFile
import com.depromeet.checkout.core.image.ImageKey
import com.depromeet.checkout.core.image.ImageStorage
import com.depromeet.checkout.infra.external.ExternalErrors
import org.springframework.http.HttpStatus
import software.amazon.awssdk.awscore.exception.AwsServiceException
import software.amazon.awssdk.core.exception.SdkException
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.services.s3.S3Client
import java.time.Clock
import java.time.Duration
import java.time.temporal.ChronoUnit

/** [ImageStorage] 의 S3 구현. 버킷은 비공개이고, 이미지는 서명한 주소로만 열린다. */
internal class S3ImageStorage(
    private val s3: S3Client,
    private val bucket: String,
    private val signer: S3ImageUrlSigner,
    private val clock: Clock,
) : ImageStorage,
    AutoCloseable {
    override fun upload(key: ImageKey, image: ImageFile) {
        call {
            s3.putObject(
                { it.bucket(bucket).key(key.value).contentType(image.contentType).cacheControl(CACHE_CONTROL) },
                RequestBody.fromBytes(image.content),
            )
        }
    }

    /**
     * 서명 시각을 정각으로 내림해, 같은 이미지는 한 시간 동안 같은 주소가 된다. 주소가 바뀌면 브라우저가 이미지를 다시 받는다.
     * 기한은 정각부터 2시간이라, 받은 주소는 1시간 넘게 열리고 2시간을 넘지 않는다.
     */
    override fun viewUrl(key: ImageKey): String = call {
        val url = s3.utilities().getUrl { it.bucket(bucket).key(key.value) }.toURI()
        signer.sign(url, clock.instant().truncatedTo(ChronoUnit.HOURS), URL_VALID_FOR).toString()
    }

    /** 저장물을 지우는 요청이 기다리므로 다시 부르는 것까지 합쳐 [DELETE_TIMEOUT] 안에 끝낸다. 못 지운 파일은 정리 예약 작업이 지운다. */
    override fun delete(key: ImageKey) {
        call {
            s3.deleteObject { request ->
                request.bucket(bucket).key(key.value).overrideConfiguration { it.apiCallTimeout(DELETE_TIMEOUT) }
            }
        }
    }

    /** S3 연결을 닫는다. 앱이 꺼질 때 Spring 이 부른다. */
    override fun close() = s3.close()

    /** S3 오류를 내부 예외로 바꾼다. 오류 메시지에 파일 이름이 들어 있을 수 있어 원인 예외를 붙이지 않는다. */
    private fun <T> call(block: () -> T): T = try {
        block()
    } catch (e: AwsServiceException) {
        throw exceptionOf(e)
    } catch (e: SdkException) {
        throw errors.unavailable("cause=${causeName(e)}")
    }

    /** S3 는 호출 한도 초과를 429 가 아니라 503 `SlowDown` 으로 알린다. */
    private fun exceptionOf(e: AwsServiceException): AppException {
        val status = if (e.isThrottlingException) HttpStatus.TOO_MANY_REQUESTS.value() else e.statusCode()
        return errors.ofStatus(status, "status=${e.statusCode()}, vendorCode=${e.awsErrorDetails()?.errorCode()}")
    }

    private companion object {
        val errors = ExternalErrors(ImageError.IMAGE_RATE_LIMITED, ImageError.IMAGE_UNAVAILABLE, "S3")
        val URL_VALID_FOR: Duration = Duration.ofHours(2)
        val DELETE_TIMEOUT: Duration = Duration.ofSeconds(3)

        /** 화면에 보인 뒤에는 같은 이름의 파일이 바뀌지 않는다. 공용 캐시에는 남기지 않는다. */
        val CACHE_CONTROL = "private, max-age=${URL_VALID_FOR.toSeconds()}, immutable"
    }
}
