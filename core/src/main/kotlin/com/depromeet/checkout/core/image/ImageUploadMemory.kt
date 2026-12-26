package com.depromeet.checkout.core.image

import com.depromeet.checkout.core.common.error.AppException
import java.time.Duration
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * 동시에 올리는 이미지가 쓰는 메모리를 [limitBytes] 안에 둔다. 파일을 메모리로 읽기 전에 파일 크기에 맞는 자리를 얻고, 자리가 없으면
 * 온 순서대로 기다린다. 작은 이미지는 여러 장, 큰 이미지는 몇 장만 함께 올라간다. 기다리는 파일은 임시 폴더에 있어 메모리를 쓰지 않는다.
 *
 * 지금 남은 메모리를 재지 않고 정해 둔 몫만 나눠 쓴다. JVM 의 남은 메모리는 아직 치우지 않은 것까지 쓰는 중으로 보여, 여유가 있어도 막게 된다.
 */
class ImageUploadMemory(private val limitBytes: Int, private val waitAtMost: Duration) {
    private val room = Semaphore(limitBytes, true)

    init {
        require(limitBytes >= ImageUpload.MAX_BYTES * COPIES) { "가장 큰 이미지 한 장도 올릴 수 없는 크기다: $limitBytes" }
    }

    /** 자리를 얻어 [block] 을 실행하고 돌려준다. [waitAtMost] 안에 얻지 못하면 `IMAGE_RATE_LIMITED` 다. [fileBytes] 는 [ImageUpload.MAX_BYTES] 이하다. */
    fun <T> use(fileBytes: Long, block: () -> T): T {
        val needed = Math.toIntExact(fileBytes * COPIES)
        if (!room.tryAcquire(needed, waitAtMost.toMillis(), TimeUnit.MILLISECONDS)) {
            throw AppException(ImageError.IMAGE_RATE_LIMITED, "올리는 중인 이미지가 많아 자리를 얻지 못했다: bytes=$fileBytes")
        }
        return try {
            block()
        } finally {
            room.release(needed)
        }
    }

    private companion object {
        /** 한 장을 올리는 동안 메모리에 있는 벌 수. 읽은 내용과 AWS SDK 가 보내려고 만드는 사본이다. */
        const val COPIES = 2
    }
}
