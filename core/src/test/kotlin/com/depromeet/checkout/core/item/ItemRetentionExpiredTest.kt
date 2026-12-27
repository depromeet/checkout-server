package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.image.FakeImageStorage
import com.depromeet.checkout.core.image.ImageFile
import com.depromeet.checkout.core.image.ImageFolder
import com.depromeet.checkout.core.image.ImageKey
import com.depromeet.checkout.core.image.pngBytes
import com.depromeet.checkout.core.job.FakeProcessingJobRepository
import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.job.ProcessingJob
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** 탈퇴한 회원의 보관 기간이 끝나 저장물을 없앤다. 테이블마다 남은 행이 없는지는 infra 의 `WithdrawnMemberCleanupStorageTest` 가 본다. */
class ItemRetentionExpiredTest {
    private val items = FakeSavedItemRepository()
    private val jobs = FakeProcessingJobRepository { items.findById(it)?.memberId }
    private val images = FakeImageStorage()
    private val service = itemService(items, jobs = jobs, images = images)

    @Test
    fun `회원의 저장물을 지운 것까지 처리 작업과 함께 없앤다`() {
        items.put(savedItem(id = 1, memberId = MEMBER_ID))
        items.put(savedItem(id = 2, memberId = MEMBER_ID, deletedAt = NOW))
        listOf(1L, 2L).forEach { createJob(it) }

        service.onMemberRetentionExpired(MEMBER_ID)

        assertEquals(emptyList(), items.all())
        assertEquals(emptyList(), jobs.all())
    }

    @Test
    fun `다른 회원의 저장물과 처리 작업은 그대로 둔다`() {
        items.put(savedItem(id = 1, memberId = MEMBER_ID))
        items.put(savedItem(id = 2, memberId = OTHER_ID))
        listOf(1L, 2L).forEach { createJob(it) }

        service.onMemberRetentionExpired(MEMBER_ID)

        assertEquals(listOf(2L), items.all().map { it.id })
        assertEquals(listOf(2L), jobs.all().map { it.savedItemId })
    }

    @Test
    fun `저장물이 없거나 이미 없앤 회원에 다시 불러도 된다`() {
        items.put(savedItem(id = 1, memberId = MEMBER_ID))

        repeat(2) { service.onMemberRetentionExpired(MEMBER_ID) }

        assertEquals(emptyList(), items.all())
    }

    @Test
    fun `담은 이미지와 업로드만 한 이미지의 파일과 기록을 없애고 다른 회원의 것은 둔다`() {
        val saved = putImage(MEMBER_ID)
        items.put(savedItem(id = 1, memberId = MEMBER_ID, imageId = saved.id))
        val uploadedOnly = putImage(MEMBER_ID)
        val others = putImage(OTHER_ID)

        service.onMemberRetentionExpired(MEMBER_ID)

        assertEquals(setOf(others.key), images.files.keys)
        assertEquals(setOf(others.id), items.findImageKeys(listOf(saved.id, uploadedOnly.id, others.id)).keys)
    }

    @Test
    fun `이미지 파일을 지우지 못하면 예외를 던지고 저장물과 이미지 기록을 남겨 다음 날 다시 지운다`() {
        val image = putImage(MEMBER_ID)
        items.put(savedItem(id = 1, memberId = MEMBER_ID, imageId = image.id))
        images.failure = IllegalStateException("저장소 실패(테스트)")

        assertFailsWith<IllegalStateException> { service.onMemberRetentionExpired(MEMBER_ID) }

        assertEquals(listOf(1L), items.all().map { it.id })
        assertEquals(image, items.findImage(image.id))

        images.failure = null
        service.onMemberRetentionExpired(MEMBER_ID)

        assertEquals(emptyList(), items.all())
        assertEquals(emptySet(), images.files.keys)
    }

    private fun putImage(memberId: Long): ItemImage {
        val image = ItemImage(UUID.randomUUID(), memberId, ImageKey.create(ImageFolder.PHOTO), "a".repeat(64), NOW)
        items.insertImage(image)
        images.upload(image.key, ImageFile(pngBytes(), "image/png"))
        return image
    }

    private fun createJob(itemId: Long) {
        jobs.create(ProcessingJob.create(itemId, JobType.ANALYZE, JobReason.INITIAL, NOW))
    }

    companion object {
        private const val MEMBER_ID = 1L
        private const val OTHER_ID = 2L
        private val NOW = Instant.parse("2026-12-12T03:00:00Z")
    }
}
