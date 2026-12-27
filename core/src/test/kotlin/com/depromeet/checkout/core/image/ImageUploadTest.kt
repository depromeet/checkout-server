package com.depromeet.checkout.core.image

import com.depromeet.checkout.core.common.error.AppException
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.test.assertEquals

class ImageUploadTest {
    @Test
    fun `실제 JPG 와 PNG 의 형식을 파일 내용으로 알아낸다`() {
        assertEquals("image/jpeg", ImageUpload.check(encoded("jpg", 640, 480)).contentType)
        assertEquals("image/png", ImageUpload.check(encoded("png", 640, 480)).contentType)
    }

    @Test
    fun `실제 JPG 의 가로와 세로를 읽는다`() {
        ImageUpload.check(encoded("jpg", 1440, 8000))

        assertEquals(ImageError.IMAGE_TOO_LARGE, rejected(encoded("jpg", 1441, 8000)))
        assertEquals(ImageError.IMAGE_TOO_LARGE, rejected(encoded("jpg", 8000, 1440)))
    }

    @Test
    fun `받지 않는 형식은 거절한다`() {
        val webp = "RIFF0000WEBPVP8 0000000000000000".toByteArray()
        val heic = byteArrayOf(0, 0, 0, 24) + "ftypheic000000000000".toByteArray()

        listOf(encoded("gif", 10, 10), encoded("bmp", 10, 10), webp, heic, "글".toByteArray(), ByteArray(0)).forEach {
            assertEquals(ImageError.IMAGE_UNSUPPORTED_TYPE, rejected(it))
        }
    }

    @Test
    fun `크기를 읽기 전에 잘린 파일은 거절한다`() {
        val jpg = encoded("jpg", 640, 480)

        (0..20).forEach { assertEquals(ImageError.IMAGE_UNSUPPORTED_TYPE, rejected(jpg.copyOf(it))) }
        (0..23).forEach { assertEquals(ImageError.IMAGE_UNSUPPORTED_TYPE, rejected(pngBytes().copyOf(it))) }
        assertEquals(ImageError.IMAGE_UNSUPPORTED_TYPE, rejected(pngBytes(width = 0)))
    }

    @Test
    fun `파일은 10MB 까지 받는다`() {
        val max = pngBytes().copyOf(ImageUpload.MAX_BYTES)

        assertEquals("image/png", ImageUpload.check(max).contentType)
        assertEquals(ImageError.IMAGE_TOO_LARGE, rejected(max.copyOf(ImageUpload.MAX_BYTES + 1)))
    }

    @Test
    fun `일반 이미지는 한 변과 넓이가 모두 기준 안이어야 한다`() {
        ImageUpload.check(pngBytes(2212, 1659))
        ImageUpload.check(pngBytes(2576, 1456))

        assertEquals(ImageError.IMAGE_TOO_LARGE, rejected(pngBytes(2577, 100)))
        assertEquals(ImageError.IMAGE_TOO_LARGE, rejected(pngBytes(2576, 1457)))
        assertEquals(ImageError.IMAGE_TOO_LARGE, rejected(pngBytes(4032, 3024)))
    }

    @Test
    fun `세로가 가로의 3배를 넘는 긴 캡처는 따로 정한 기준으로 받는다`() {
        ImageUpload.check(pngBytes(1440, 8000))
        ImageUpload.check(pngBytes(1179, 8000))

        assertEquals(ImageError.IMAGE_TOO_LARGE, rejected(pngBytes(1441, 8000)))
        assertEquals(ImageError.IMAGE_TOO_LARGE, rejected(pngBytes(1179, 8001)))
        // 딱 3배는 긴 캡처가 아니다.
        assertEquals(ImageError.IMAGE_TOO_LARGE, rejected(pngBytes(1000, 3000)))
    }

    private fun rejected(content: ByteArray) = assertThrows<AppException> { ImageUpload.check(content) }.errorCode

    private fun encoded(format: String, width: Int, height: Int): ByteArray = ByteArrayOutputStream().also {
        check(ImageIO.write(BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), format, it))
    }.toByteArray()
}
