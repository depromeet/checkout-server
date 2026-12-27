package com.depromeet.checkout.core.image

import com.depromeet.checkout.core.common.error.AppException
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

@Timeout(10)
class ImageUploadMemoryTest {
    // 한 장이 파일 크기의 두 배를 쓰므로 10MB 두 장 몫이다.
    private val limit = ImageUpload.MAX_BYTES * 4

    @Test
    fun `큰 이미지는 두 장까지, 작은 이미지는 여러 장이 함께 올라간다`() {
        assertEquals(IMAGE_RATE_LIMITED, errorAfterHolding(count = 2, bytes = MAX))
        assertEquals(null, errorAfterHolding(count = 10, bytes = MAX / 10))
    }

    @Test
    fun `자리가 없으면 앞의 이미지가 끝날 때까지 기다렸다가 올라간다`() {
        val memory = ImageUploadMemory(limit, Duration.ofSeconds(5))

        holding(memory, count = 2, bytes = MAX) { release, executor ->
            val waiting: Future<String> = executor.submit<String> { memory.use(MAX) { "올림" } }
            release()

            assertEquals("올림", waiting.get())
        }
    }

    @Test
    fun `올리다 실패해도 자리를 돌려준다`() {
        val memory = ImageUploadMemory(limit, Duration.ZERO)

        repeat(3) { assertFailsWith<IllegalStateException> { memory.use(MAX) { error("저장소 장애") } } }

        assertEquals("올림", memory.use(MAX) { "올림" })
    }

    @Test
    fun `가장 큰 이미지 한 장도 못 올리는 크기로는 만들 수 없다`() {
        assertFailsWith<IllegalArgumentException> { ImageUploadMemory(ImageUpload.MAX_BYTES, Duration.ZERO) }
    }

    /** [count] 장을 올리는 중에 한 장을 더 올렸을 때의 오류. 올라가면 null 이다. */
    private fun errorAfterHolding(count: Int, bytes: Long): ImageError? {
        val memory = ImageUploadMemory(limit, Duration.ZERO)
        var error: ImageError? = null
        holding(memory, count, bytes) { _, _ ->
            val failure = runCatching { memory.use(bytes) {} }.exceptionOrNull()
            error = (failure as AppException?)?.errorCode as ImageError?
        }
        return error
    }

    private fun holding(
        memory: ImageUploadMemory,
        count: Int,
        bytes: Long,
        block: (release: () -> Unit, executor: ExecutorService) -> Unit,
    ) {
        val started = CountDownLatch(count)
        val end = CountDownLatch(1)
        Executors.newVirtualThreadPerTaskExecutor().use { executor ->
            val held = List(count) {
                executor.submit {
                    memory.use(bytes) {
                        started.countDown()
                        end.await()
                    }
                }
            }
            try {
                started.await()
                block(end::countDown, executor)
            } finally {
                end.countDown()
            }
            held.forEach { it.get() }
        }
    }

    private companion object {
        const val MAX = ImageUpload.MAX_BYTES.toLong()
        val IMAGE_RATE_LIMITED = ImageError.IMAGE_RATE_LIMITED
    }
}
