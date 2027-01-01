package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.common.error.CommonError
import com.depromeet.checkout.core.common.error.ErrorCode
import com.depromeet.checkout.core.image.FakeImageStorage
import com.depromeet.checkout.core.image.ImageKey
import com.depromeet.checkout.core.job.FakeProcessingJobRepository
import com.depromeet.checkout.core.member.FakeMemberRepository
import com.depromeet.checkout.core.member.agreedMember
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 이미지 한 번에 담기(I-7 `IMAGE`). 링크와 같은 규칙은 [ItemBatchSaveTest] 가 본다. */
class ItemBatchImageSaveTest {
    private val clock = FixedClock(NOW)
    private val items = FakeSavedItemRepository()
    private val members = FakeMemberRepository()
    private val jobs = FakeProcessingJobRepository { items.findById(it)?.memberId }
    private val memberId = members.save(agreedMember()).id!!
    private val service = service(imageBatch = 3)

    @Test
    fun `새로 담은 이미지는 목록에서 보낸 순서대로 보이고 담은 방법만 남긴다`() {
        val ids = uploaded(3)

        val result = save(ids, source = ImportSource.NOTION)

        assertTrue(result.created)
        assertEquals(ItemDailyLimit(3, 5, NEXT_MONDAY), result.limit)
        val batch = assertNotNull(result.batch)
        assertEquals(ItemType.IMAGE to 3, batch.itemType to batch.totalCount)
        val saved = service.list(memberId, ItemFilter.ALL, null, 20).items.map { items.findById(it.itemId)!! }
        assertEquals(ids, saved.map { it.imageId.toString() })
        saved.forEach {
            assertEquals(SaveRoute.BATCH to batch.batchId, it.saveRoute to it.importBatchId)
            assertNull(it.importSource)
        }
    }

    @Test
    fun `메모 없는 이미지는 정리할 것이 없어 담자마자 끝난 것이고 또 담을 수 있다`() {
        val batch = save(uploaded(2)).batch!!

        assertEquals(ImportBatchStatus.DONE to 2, batch.status to batch.finishedCount)
        assertTrue(jobs.all().isEmpty())
        assertTrue(save(uploaded(1)).created)
    }

    @Test
    fun `이미 담은 이미지와 요청 안에서 겹치는 이미지는 빼고 담는다`() {
        val saved = upload("a")
        service.saveImage(memberId, saved, null)

        val result = save(listOf(saved, upload("b"), upload("b")))

        assertEquals(2, result.duplicateCount)
        assertEquals(1, result.batch?.totalCount)
        assertEquals(2, result.limit.used)
    }

    @Test
    fun `모두 겹치면 담지 않고 이미지 한도를 준다`() {
        val saved = upload("a")
        service.saveImage(memberId, saved, null)

        val result = save(listOf(saved, upload("a")))

        assertEquals(ImportBatchSaveResult(null, false, 2, ItemDailyLimit(1, 5, NEXT_MONDAY)), result)
    }

    @Test
    fun `담을 수 없는 이미지가 하나라도 섞이면 아무것도 담지 않는다`() {
        val deleted = upload("deleted")
        service.saveImage(memberId, deleted, null)
        items.delete(items.findIdsIncludingDeleted(memberId).single(), NOW)
        val expired = upload("expired", uploadedAt = NOW.minus(ItemImage.KEEP_UNSAVED))
        val others = upload("others", owner = members.save(agreedMember()).id!!)

        listOf(null, "uuid 가 아니다", UUID.randomUUID().toString(), deleted, expired, others).forEach {
            assertRejected(ItemError.ITEM_IMAGE_NOT_FOUND, request(listOf(upload("ok"), it)))
        }
        assertEquals(1, items.findIdsIncludingDeleted(memberId).size)
    }

    @Test
    fun `이번 주 남은 이미지보다 많으면 일부만 담지 않고 링크 한도는 줄지 않는다`() {
        save(uploaded(3))

        assertRejected(ItemError.ITEM_SAVE_LIMIT_EXCEEDED, request(uploaded(3)))
        assertEquals(5, save(uploaded(2)).limit.used)
        assertEquals(0, service.limits(memberId).save.used)
    }

    @Test
    fun `링크를 정리하는 중이면 이미지도 한 번에 담을 수 없다`() {
        service.saveBatch(memberId, links())

        assertRejected(ItemError.ITEM_BATCH_IN_PROGRESS, request(uploaded(1)))
        assertEquals(1, service.limits(memberId).save.used)
    }

    @Test
    fun `같은 requestId 로 다시 보내면 종류가 달라도 처음 담은 것과 그 종류의 한도를 준다`() {
        val requestId = UUID.randomUUID().toString()
        val first = save(uploaded(2), requestId)

        val again = service.saveBatch(memberId, links(requestId))

        assertEquals(first.copy(created = false), again)
    }

    @Test
    fun `개수가 0이거나 한 번에 담을 수 있는 수를 넘거나 링크를 함께 보내면 INVALID_INPUT 이다`() {
        val valid = request(uploaded(1))
        listOf(
            valid.copy(imageIds = null),
            valid.copy(imageIds = emptyList()),
            valid.copy(imageIds = uploaded(4)),
            valid.copy(urls = listOf("https://example.com/1")),
        ).forEach { assertRejected(CommonError.INVALID_INPUT, it) }
    }

    @Test
    fun `이미지 API 를 꺼 두었으면 이미지는 INVALID_INPUT 이고 링크는 담을 수 있다`() {
        val closed = service(imageBatch = 0)

        val error = assertFailsWith<AppException> { closed.saveBatch(memberId, request(uploaded(1))) }

        assertEquals(CommonError.INVALID_INPUT, error.errorCode)
        assertTrue(closed.saveBatch(memberId, links()).created)
    }

    @Test
    fun `남은 한도에서 한 번에 담을 수 있는 이미지 수를 준다`() {
        assertEquals(3, service.limits(memberId).imageBatchMax)
    }

    private fun service(imageBatch: Int) = itemService(
        items,
        members,
        jobs,
        settings = ItemLimitSettings(10, retryDaily = 5, reclassifyDaily = 5, imageWeekly = 5, imageBatch = imageBatch),
        images = FakeImageStorage(),
        clock = clock,
    )

    private fun save(
        imageIds: List<String?>,
        requestId: String = UUID.randomUUID().toString(),
        source: ImportSource? = null,
    ) = service.saveBatch(memberId, request(imageIds, requestId, source))

    private fun request(
        imageIds: List<String?>,
        requestId: String = UUID.randomUUID().toString(),
        source: ImportSource? = null,
    ) = ImportBatchRequest(requestId, ItemType.IMAGE, urls = null, imageIds = imageIds, source = source)

    private fun links(requestId: String = UUID.randomUUID().toString()) =
        ImportBatchRequest(requestId, ItemType.LINK, listOf("https://example.com/1"), imageIds = null, source = null)

    private fun uploaded(count: Int): List<String> = List(count) { upload(UUID.randomUUID().toString()) }

    /** 올리기(I-10)를 마친 이미지. [content] 가 같으면 같은 이미지다. */
    private fun upload(
        content: String,
        owner: Long = memberId,
        uploadedAt: Instant = NOW - Duration.ofHours(1),
    ): String {
        val id = UUID.randomUUID()
        items.insertImage(ItemImage(id, owner, ImageKey("photos/$id"), sha256(content.toByteArray()), uploadedAt))
        return id.toString()
    }

    private fun assertRejected(expected: ErrorCode, request: ImportBatchRequest) =
        assertEquals(expected, assertFailsWith<AppException> { service.saveBatch(memberId, request) }.errorCode)

    companion object {
        /** 2027-01-01 은 금요일이다. */
        private val NOW = Instant.parse("2027-01-01T03:00:00Z")
        private val NEXT_MONDAY = Instant.parse("2027-01-03T15:00:00Z")
    }
}
