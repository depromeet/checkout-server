package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.image.FakeImageStorage
import com.depromeet.checkout.core.image.ImageError
import com.depromeet.checkout.core.image.ImageFile
import com.depromeet.checkout.core.image.ImageFolder
import com.depromeet.checkout.core.image.ImageKey
import com.depromeet.checkout.core.image.pngBytes
import com.depromeet.checkout.core.member.FakeMemberRepository
import com.depromeet.checkout.core.member.signUpAgreed
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 복사해 둔 썸네일 파일(인스타그램 게시물)을 화면에 주고 저장물과 함께 지우는 일. */
@ExtendWith(OutputCaptureExtension::class)
class ItemThumbnailTest {
    private val members = FakeMemberRepository()
    private val items = FakeSavedItemRepository()
    private val images = FakeImageStorage()
    private val service = itemService(
        items,
        members,
        images = images,
        clock = FixedClock(Instant.parse("2026-12-28T03:00:00Z")),
    )
    private val memberId = members.signUpAgreed("1")

    @Test
    fun `목록과 현황과 상세가 복사해 둔 썸네일을 여는 주소를 준다`() {
        val item = itemWithThumbnail()
        val url = images.viewUrl(item.thumbnailKey!!)

        val listed = service.list(memberId, ItemFilter.ALL, null, 20).items.single()
        val summary = service.summary(memberId)
        val detail = service.detail(memberId, item.id!!)

        assertEquals(
            List(4) { url },
            listOf(
                listed.thumbnailUrl,
                summary.recent.single().thumbnailUrl,
                summary.unconfirmedThumbnailUrl,
                detail.thumbnailUrl,
            ),
        )
        assertEquals(ItemCardType.A, listed.cardType)
        assertEquals(List(2) { item.originalUrl }, listOf(listed.originalUrl, detail.originalUrl))
    }

    @Test
    fun `글 정리 뒤 벡터를 만들다 실패한 저장물도 썸네일을 준다`() {
        val item = itemWithThumbnail(processStatus = ProcessStatus.FAILED)
        val url = images.viewUrl(item.thumbnailKey!!)

        assertEquals(url, service.list(memberId, ItemFilter.ALL, null, 20).items.single().thumbnailUrl)
        assertEquals(url, service.summary(memberId).unconfirmedThumbnailUrl)
        assertEquals(url, service.detail(memberId, item.id!!).thumbnailUrl)
    }

    @Test
    fun `글 정리 결과가 저장되지 않은 저장물은 파일이 없을 수 있어 썸네일을 주지 않는다`() {
        val item = itemWithThumbnail(processStatus = ProcessStatus.FAILED, title = null)

        assertNull(service.list(memberId, ItemFilter.ALL, null, 20).items.single().thumbnailUrl)
        assertNull(service.summary(memberId).unconfirmedThumbnailUrl)
        assertNull(service.detail(memberId, item.id!!).thumbnailUrl)
    }

    @Test
    fun `현황의 카테고리 썸네일도 복사해 둔 썸네일을 여는 주소를 준다`() {
        val item = itemWithThumbnail(category = Category.PLACE, ogImageUrl = "https://example.com/expired.jpg")
        itemWithThumbnail(processStatus = ProcessStatus.FAILED, title = null, category = Category.CONTENT)

        val thumbnails = service.summary(memberId).categories.associate { it.category to it.thumbnailUrl }

        assertEquals(images.viewUrl(item.thumbnailKey!!), thumbnails[Category.PLACE])
        assertNull(thumbnails[Category.CONTENT])
    }

    @Test
    fun `인사이트도 복사해 둔 썸네일을 여는 주소를 준다`() {
        val withAddress = itemWithThumbnail(ogImageUrl = "https://example.com/expired.jpg")
        val withoutAddress = itemWithThumbnail()
        itemWithThumbnail(processStatus = ProcessStatus.FAILED, title = null)

        val thumbnails = service.insight(memberId)!!.thumbnailUrls

        assertEquals(
            setOf(withAddress, withoutAddress).map { images.viewUrl(it.thumbnailKey!!) }.toSet(),
            thumbnails.toSet(),
        )
    }

    @Test
    fun `저장물을 지우면 썸네일 파일도 지운다`() {
        val item = itemWithThumbnail()

        service.delete(memberId, item.id!!)

        assertTrue(images.files.isEmpty())
        assertNull(items.findById(item.id!!)!!.thumbnailKey)
    }

    @Test
    fun `썸네일 파일을 지우지 못해도 저장물은 지워지고 새벽 정리 작업이 다시 지운다`(output: CapturedOutput) {
        val item = itemWithThumbnail()
        images.failure = AppException(ImageError.IMAGE_UNAVAILABLE, "status=503")

        service.delete(memberId, item.id!!)

        assertNotNull(items.findById(item.id!!)!!.deletedAt)
        val line = output.out.lines().single { "이미지를 지우지 못해" in it }
        assertTrue(line.endsWith("savedItemId=${item.id}, cause=IMAGE_UNAVAILABLE, detail=status=503"), line)
        images.failure = null
        assertEquals(1, service.removeImages())
        assertTrue(images.files.isEmpty())
        assertEquals(0, service.removeImages())
    }

    @Test
    fun `새벽 정리 작업은 지우지 않은 저장물의 썸네일을 둔다`() {
        itemWithThumbnail()

        assertEquals(0, service.removeImages())
        assertEquals(1, images.files.size)
    }

    @Test
    fun `탈퇴한 회원의 보관 기간이 끝나면 지운 저장물의 것까지 썸네일 파일을 지운다`() {
        itemWithThumbnail()
        itemWithThumbnail(deletedAt = Instant.parse("2026-12-27T00:00:00Z"))

        service.onMemberRetentionExpired(memberId)

        assertTrue(images.files.isEmpty() && items.all().isEmpty())
    }

    @Test
    fun `보관 기간이 끝났을 때 썸네일 파일을 지우지 못하면 저장물을 남겨 다음 날 다시 지운다`() {
        itemWithThumbnail()
        images.failure = AppException(ImageError.IMAGE_UNAVAILABLE, "status=503")

        assertFailsWith<AppException> { service.onMemberRetentionExpired(memberId) }

        assertEquals(1, items.all().size)
    }

    private fun itemWithThumbnail(
        processStatus: ProcessStatus = ProcessStatus.DONE,
        deletedAt: Instant? = null,
        title: String? = "홍길동의 성수동 카페 게시물",
        category: Category? = Category.PLACE,
        ogImageUrl: String? = null,
    ): SavedItem {
        val key = ImageKey.create(ImageFolder.THUMBNAIL)
        images.files[key] = ImageFile(pngBytes(), "image/png")
        return items.put(
            savedItem(
                memberId = memberId,
                originalUrl = "https://www.instagram.com/p/DXtnrWFEt1z/",
                title = title,
                ogImageUrl = ogImageUrl,
                category = category,
                processStatus = processStatus,
                deletedAt = deletedAt,
                thumbnailKey = key,
            ),
        )
    }
}
