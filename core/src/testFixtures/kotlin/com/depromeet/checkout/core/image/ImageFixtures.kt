package com.depromeet.checkout.core.image

import java.nio.ByteBuffer

/** 크기만 적힌 PNG 머리. [seed] 가 다르면 파일 내용이 다르다. */
fun pngBytes(width: Int = 100, height: Int = 100, seed: Int = 0): ByteArray = ByteBuffer.allocate(33)
    .put(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
    .putInt(13)
    .put("IHDR".toByteArray())
    .putInt(width)
    .putInt(height)
    .put(byteArrayOf(8, 2, 0, 0, 0))
    .putInt(seed)
    .array()

/** 메모리에 두는 [ImageStorage]. 볼 주소는 파일 이름으로 만든다. */
class FakeImageStorage : ImageStorage {
    val files = linkedMapOf<ImageKey, ImageFile>()

    /** 채우면 올리기 · 지우기가 이 예외로 실패한다. */
    var failure: Exception? = null

    /** 올리는 동안 일어나는 일. 파일이 아직 없을 때 부른다. */
    var whileUploading: () -> Unit = {}

    /** 지우기를 부른 횟수. 실패한 것도 센다. */
    var deleteCalls = 0
        private set

    override fun upload(key: ImageKey, image: ImageFile) {
        failure?.let { throw it }
        whileUploading()
        files[key] = image
    }

    override fun viewUrl(key: ImageKey): String = "https://images.example.com/${key.value}?signed"

    override fun delete(key: ImageKey) {
        deleteCalls++
        failure?.let { throw it }
        files.remove(key)
    }
}
