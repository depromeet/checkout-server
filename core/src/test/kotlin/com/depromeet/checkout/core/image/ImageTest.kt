package com.depromeet.checkout.core.image

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class ImageTest {
    @Test
    fun `파일 이름은 폴더 아래 무작위 값이다`() {
        val key = ImageKey.create(ImageFolder.PHOTO)

        assertTrue(Regex("photos/[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}").matches(key.value), key.value)
    }

    @Test
    fun `만들 때마다 이름이 다르다`() {
        assertNotEquals(ImageKey.create(ImageFolder.PHOTO), ImageKey.create(ImageFolder.PHOTO))
    }

    @Test
    fun `썸네일은 사진과 다른 폴더에 둔다`() {
        val key = ImageKey.create(ImageFolder.THUMBNAIL)

        assertEquals("thumbnails", key.value.substringBefore('/'))
    }

    @Test
    fun `저장해 둔 이름으로 다시 만들 수 있다`() {
        val key = ImageKey.create(ImageFolder.PHOTO)

        assertEquals(key, ImageKey(key.value))
    }

    @Test
    fun `우리가 만든 형식이 아닌 이름은 받지 않는다`() {
        val uuid = ImageKey.create(ImageFolder.PHOTO).value.substringAfter('/')

        listOf("", uuid, "backup/$uuid", "photos/", "photos/1", "photos/../$uuid", "photos/$uuid/a").forEach {
            assertThrows<IllegalArgumentException>(it) { ImageKey(it) }
        }
    }

    @Test
    fun `빈 이미지는 받지 않는다`() {
        assertThrows<IllegalArgumentException> { ImageFile(ByteArray(0), "image/png") }
    }

    @Test
    fun `이미지가 아닌 형식은 받지 않는다`() {
        assertThrows<IllegalArgumentException> { ImageFile(byteArrayOf(1), "text/html") }
    }

    @Test
    fun `스크립트를 담을 수 있는 SVG 는 저장할 수 없다`() {
        assertThrows<IllegalArgumentException> { ImageFile(byteArrayOf(1), "image/svg+xml") }
    }
}
