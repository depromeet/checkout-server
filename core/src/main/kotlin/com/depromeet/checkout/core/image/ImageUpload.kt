package com.depromeet.checkout.core.image

import com.depromeet.checkout.core.common.error.AppException
import java.io.ByteArrayInputStream
import java.io.IOException
import javax.imageio.ImageIO
import javax.imageio.stream.MemoryCacheImageInputStream

/**
 * 사용자가 올린 파일이 받을 수 있는 이미지인지 정한다(spec `be/api-import.md` I-10). 화면이 기준 안으로 줄여서 올리고, 서버는 줄이지 않는다.
 * 형식은 확장자나 요청이 말한 형식이 아니라 파일 내용으로 본다. 화소를 펼치지 않고 머리 부분만 읽어 메모리를 쓰지 않는다.
 *
 * 크기 기준은 Claude 가 이미지를 줄이지 않고 보는 크기다. 세로로 긴 캡처는 줄이면 글자가 깨져 따로 둔다.
 */
object ImageUpload {
    const val MAX_BYTES = 10 * 1024 * 1024

    /** 파일을 읽기 전에 크기만 본다. 넘으면 `IMAGE_TOO_LARGE` 다. */
    fun checkSize(bytes: Long) {
        if (bytes > MAX_BYTES) throw AppException(ImageError.IMAGE_TOO_LARGE, "bytes=$bytes")
    }

    /** 받을 수 없으면 `IMAGE_UNSUPPORTED_TYPE` 이나 `IMAGE_TOO_LARGE` 다. */
    fun check(content: ByteArray): ImageFile {
        checkSize(content.size.toLong())
        val header = readHeader(content)
            ?: throw AppException(ImageError.IMAGE_UNSUPPORTED_TYPE, "bytes=${content.size}")
        if (!header.fits()) {
            throw AppException(ImageError.IMAGE_TOO_LARGE, "width=${header.width}, height=${header.height}")
        }
        return ImageFile(content, header.contentType)
    }

    /** JPG · PNG 가 아니거나 크기를 읽을 수 없으면 null 이다. */
    private fun readHeader(content: ByteArray): Header? =
        MemoryCacheImageInputStream(ByteArrayInputStream(content)).use { input ->
            val reader = ImageIO.getImageReaders(input).asSequence().firstOrNull() ?: return null
            try {
                val contentType = CONTENT_TYPES[reader.formatName] ?: return null
                reader.input = input
                Header(contentType, reader.getWidth(0).toLong(), reader.getHeight(0).toLong())
            } catch (_: IOException) {
                null
            } finally {
                reader.dispose()
            }
        }

    private fun Header.fits(): Boolean = if (height > width * TALL_RATIO) {
        width <= TALL_MAX_WIDTH && height <= TALL_MAX_HEIGHT
    } else {
        width <= MAX_SIDE && height <= MAX_SIDE && patches(width) * patches(height) <= MAX_PATCHES
    }

    private fun patches(side: Long): Long = (side + PATCH - 1) / PATCH

    private class Header(val contentType: String, val width: Long, val height: Long)

    /** 받는 형식. [ImageIO] 가 부르는 이름과 저장할 형식이다. */
    private val CONTENT_TYPES = mapOf("JPEG" to "image/jpeg", "png" to "image/png")

    private const val MAX_SIDE = 2576L
    private const val PATCH = 28L
    private const val MAX_PATCHES = 4784L

    /** 세로가 가로의 이 배수를 넘으면 긴 캡처다. */
    private const val TALL_RATIO = 3L
    private const val TALL_MAX_WIDTH = 1440L
    private const val TALL_MAX_HEIGHT = 8000L
}
