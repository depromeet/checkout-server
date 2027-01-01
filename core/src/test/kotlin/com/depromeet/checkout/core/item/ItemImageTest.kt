package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.common.error.CommonError
import com.depromeet.checkout.core.image.FakeImageStorage
import com.depromeet.checkout.core.image.ImageError
import com.depromeet.checkout.core.image.ImageUpload
import com.depromeet.checkout.core.image.pngBytes
import com.depromeet.checkout.core.job.FakeJobQueue
import com.depromeet.checkout.core.job.FakeProcessingJobRepository
import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.link.Platform
import com.depromeet.checkout.core.member.AuthError
import com.depromeet.checkout.core.member.FakeMemberRepository
import com.depromeet.checkout.core.member.aiTransferWithdrawnMember
import com.depromeet.checkout.core.member.signUpAgreed
import com.depromeet.checkout.core.member.withdrawAndSignUpAgain
import com.depromeet.checkout.core.metric.BehaviorEventName
import com.depromeet.checkout.core.metric.EntryPath
import com.depromeet.checkout.core.metric.FakeBehaviorEventRepository
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@ExtendWith(OutputCaptureExtension::class)
class ItemImageTest {
    private val clock = FixedClock(NOW)
    private val members = FakeMemberRepository()
    private val items = FakeSavedItemRepository()
    private val jobs = FakeProcessingJobRepository()
    private val queue = FakeJobQueue()
    private val images = FakeImageStorage()
    private val settings =
        ItemLimitSettings(linkWeekly = 1, retryDaily = 5, reclassifyDaily = 5, imageWeekly = 2, imageBatch = 20)
    private val events = FakeBehaviorEventRepository()
    private val service = itemService(
        items,
        members,
        jobs,
        queue = queue,
        settings = settings,
        behaviorEvents = events,
        images = images,
        clock = clock,
    )
    private val memberId = members.signUpAgreed("1")
    private val otherId = members.signUpAgreed("2")

    @Test
    fun `이미지를 올리면 파일만 저장하고 저장물은 만들지 않는다`() {
        val imageId = upload()

        val image = items.findImage(imageId)!!
        assertEquals("image/png", images.files.getValue(image.key).contentType)
        assertTrue(items.all().isEmpty())
    }

    @Test
    fun `받을 수 없는 파일이면 아무것도 남기지 않는다`() {
        assertEquals(ImageError.IMAGE_UNSUPPORTED_TYPE, rejected { service.uploadImage(memberId, "글".toByteArray()) })

        assertTrue(images.files.isEmpty())
    }

    @Test
    fun `크기를 넘거나 차례를 얻지 못한 이미지는 파일을 읽지 않는다`() {
        val max = ImageUpload.MAX_BYTES.toLong()
        val tooLarge = rejected { service.uploadImage(memberId, max + 1) { error("읽지 않는다") } }
        // 가장 큰 이미지 한 장이 자리를 다 쓰는 동안 다른 이미지가 온다.
        lateinit var busy: Any
        service.uploadImage(memberId, max) {
            busy = rejected { service.uploadImage(otherId, 1) { error("읽지 않는다") } }
            pngBytes()
        }

        assertEquals(ImageError.IMAGE_TOO_LARGE, tooLarge)
        assertEquals(ImageError.IMAGE_RATE_LIMITED, busy)
    }

    @Test
    fun `외부 AI 전송 동의를 철회한 회원은 올리지도 담지도 못한다`() {
        val withdrawn = members.save(aiTransferWithdrawnMember()).id!!

        val upload = rejected { service.uploadImage(withdrawn, pngBytes()) }
        val save = rejected { service.saveImage(withdrawn, null, null) }

        assertEquals(AuthError.AUTH_TERMS_AGREEMENT_REQUIRED, upload)
        assertEquals(AuthError.AUTH_TERMS_AGREEMENT_REQUIRED, save)
    }

    @Test
    fun `올린 이미지를 메모와 함께 담으면 링크처럼 정리 전 저장물이 된다`() {
        val imageId = upload()

        val result = save(imageId, "  영수증 ")

        assertFalse(result.alreadySaved)
        val url = images.viewUrl(items.findImage(imageId)!!.key)
        val card = result.card
        assertEquals(ItemType.IMAGE, card.itemType)
        assertEquals(ItemCardType.A, card.cardType)
        assertEquals("영수증", card.memo)
        assertEquals(url to url, card.thumbnailUrl to card.originalUrl)
        assertEquals(Platform.OTHER to null, card.platform to card.platformName)
        val item = items.findById(card.itemId)!!
        assertEquals(ProcessStatus.PENDING to null, item.processStatus to item.category)
    }

    @Test
    fun `메모와 함께 담으면 채팅에서 메모로 찾도록 처음 정리 작업을 만들어 발행한다`() {
        val itemId = save(upload(), "거실 인테리어 참고").card.itemId

        val job = jobs.all().single()
        assertEquals(itemId, job.savedItemId)
        assertEquals(JobType.ANALYZE to JobReason.INITIAL, job.jobType to job.reason)
        assertEquals(listOf(job.id), queue.published)
    }

    @Test
    fun `메모 없이 담으면 작업 없이 정리가 끝난 기타 저장물이 된다`() {
        val itemId = save(upload(), "  ").card.itemId

        assertTrue(jobs.all().isEmpty())
        val item = items.findById(itemId)!!
        assertEquals(ProcessStatus.DONE, item.processStatus)
        assertEquals(Category.ETC to CategorySource.AI, item.category to item.categorySource)
        assertEquals(listOf(itemId), service.importStatus(memberId, listOf(itemId)).completedItemIds)
    }

    @Test
    fun `이미 담은 이미지를 새 메모와 함께 다시 담아도 작업을 또 만들지 않는다`() {
        val imageId = upload()
        save(imageId, "처음 메모")

        save(imageId, "새 메모")

        assertEquals(1, jobs.all().size)
    }

    @Test
    fun `일주일 한도를 다 쓰면 담지 못하고 월요일 0시에 다시 채워진다`() {
        save(upload(seed = 1))
        val second = save(upload(seed = 2))
        val third = upload(seed = 3)

        assertEquals(ItemDailyLimit(2, 2, NEXT_MONDAY), second.limit)
        assertEquals(ItemError.ITEM_SAVE_LIMIT_EXCEEDED, rejected { save(third) })

        clock.advance(Duration.between(clock.instant(), NEXT_MONDAY))
        assertEquals(1, save(upload(seed = 3)).limit.used)
    }

    @Test
    fun `한도 안내는 이미지에도 맞게 오늘이라고 말하지 않는다`() {
        assertFalse("오늘" in ItemError.ITEM_SAVE_LIMIT_EXCEEDED.message)
    }

    @Test
    fun `탈퇴하고 같은 계정으로 다시 가입해도 이번 주에 담은 이미지를 이어 센다`() {
        save(upload(seed = 1))
        save(upload(seed = 2))
        val again = members.withdrawAndSignUpAgain(memberId)
        val imageId = assertIs<ImageUploadResult.Uploaded>(service.uploadImage(again, pngBytes(seed = 3))).imageId

        val error = rejected { service.saveImage(again, imageId.toString(), null) }

        assertEquals(ItemError.ITEM_SAVE_LIMIT_EXCEEDED, error)
        assertEquals(2, service.limits(again).saveImage.used)
    }

    @Test
    fun `링크 한도를 다 써도 이미지를 담고 이미지 한도를 다 써도 링크를 담는다`() {
        service.save(memberId, "https://example.com/a", null)
        repeat(2) { save(upload(seed = it)) }
        repeat(2) { service.saveImage(otherId, uploadBy(otherId, seed = it).toString(), null) }

        val link = service.save(otherId, "https://example.com/a", null)

        assertEquals(1, link.saveLimit.used)
        listOf(memberId, otherId).map { service.limits(it) }.forEach {
            assertEquals(ItemDailyLimit(1, 1, NEXT_MONDAY), it.save)
            assertEquals(ItemDailyLimit(2, 2, NEXT_MONDAY), it.saveImage)
        }
    }

    @Test
    fun `담은 이미지를 지워도 이번 주에 담은 개수는 그대로다`() {
        service.delete(memberId, save(upload(seed = 1)).card.itemId)

        assertEquals(1, service.limits(memberId).saveImage.used)
    }

    @Test
    fun `같은 이미지를 다시 올리면 이미 담은 저장물을 주고 파일을 또 올리지 않는다`() {
        val saved = save(upload())

        val result = service.uploadImage(memberId, pngBytes())

        assertEquals(ImageUploadResult.AlreadySaved(saved.card.itemId), result)
        assertEquals(1, images.files.size)
    }

    @Test
    fun `다른 회원이 담은 같은 이미지는 새로 올린다`() {
        save(upload())

        assertIs<ImageUploadResult.Uploaded>(service.uploadImage(otherId, pngBytes()))
    }

    @Test
    fun `줄인 파일이 달라도 원본 해시가 같으면 이미 담은 저장물을 준다`() {
        val saved = save(upload(seed = 1, originalHash = HASH))

        val result = service.uploadImage(memberId, pngBytes(seed = 2), HASH.uppercase())

        assertEquals(ImageUploadResult.AlreadySaved(saved.card.itemId), result)
        assertEquals(1, images.files.size)
    }

    @Test
    fun `줄인 파일이 같아도 원본 해시가 다르면 다른 이미지로 올린다`() {
        save(upload(originalHash = HASH))

        assertIs<ImageUploadResult.Uploaded>(service.uploadImage(memberId, pngBytes(), "b".repeat(64)))
    }

    @Test
    fun `원본 해시가 같아도 다른 회원이 담은 이미지는 새로 올린다`() {
        save(upload(originalHash = HASH))

        assertIs<ImageUploadResult.Uploaded>(service.uploadImage(otherId, pngBytes(), HASH))
    }

    @Test
    fun `원본 해시가 이미 담은 이미지와 같아도 올린 파일의 형식을 검사한다`() {
        save(upload(originalHash = HASH))

        val error = rejected { service.uploadImage(memberId, "글".toByteArray(), HASH) }

        assertEquals(ImageError.IMAGE_UNSUPPORTED_TYPE, error)
    }

    @Test
    fun `원본 해시가 16진수 64자가 아니면 파일을 읽지 않고 거절한다`() {
        listOf("", HASH.drop(1), HASH + "a", "g".repeat(64)).forEach { hash ->
            val error = rejected { service.uploadImage(memberId, 1, hash) { error("읽지 않는다") } }

            assertEquals(CommonError.INVALID_INPUT, error, hash)
        }
    }

    @Test
    fun `같은 imageId 를 다시 보내거나 두 번 올린 같은 이미지를 담으면 기존 저장물을 준다`() {
        val first = upload()
        val second = upload()
        val saved = save(first, "처음 메모")

        // 24시간이 지나도 이미 담은 이미지면 기존 저장물이다.
        clock.advance(Duration.ofHours(25))
        val again = save(first, "새 메모")
        val same = save(second, "새 메모")

        listOf(again, same).forEach {
            assertTrue(it.alreadySaved)
            assertEquals(saved.card.itemId to "처음 메모", it.card.itemId to it.card.memo)
            assertEquals(1, it.limit.used)
        }
    }

    @Test
    fun `담을 수 없는 imageId 는 모두 이미지를 찾을 수 없다고 답한다`() {
        val others = assertIs<ImageUploadResult.Uploaded>(service.uploadImage(otherId, pngBytes())).imageId
        val expired = upload(seed = 1)
        clock.advance(Duration.ofHours(24))

        listOf(null, "abc", UUID.randomUUID().toString(), others.toString(), expired.toString()).forEach {
            val error = rejected { service.saveImage(memberId, it, null) }
            assertEquals(ItemError.ITEM_IMAGE_NOT_FOUND, error, it)
        }
    }

    @Test
    fun `담은 뒤 지운 이미지는 파일을 지우지 못했어도 다시 담지 못한다`() {
        val imageId = upload()
        val itemId = save(imageId).card.itemId
        images.failure = IllegalStateException("저장소 장애")
        service.delete(memberId, itemId)

        assertEquals(ItemError.ITEM_IMAGE_NOT_FOUND, rejected { save(imageId) })
    }

    @Test
    fun `저장물을 지우면 이미지 파일과 기록도 지운다`() {
        val imageId = upload()

        service.delete(memberId, save(imageId).card.itemId)

        assertTrue(images.files.isEmpty())
        assertNull(items.findImage(imageId))
    }

    @Test
    fun `파일을 지우지 못해도 저장물은 지워지고 정리 작업이 다시 지운다`() {
        val imageId = upload()
        val itemId = save(imageId).card.itemId
        images.failure = IllegalStateException("저장소 장애")

        service.delete(memberId, itemId)

        assertNotNull(items.findById(itemId)!!.deletedAt)
        assertEquals(0, service.removeImages())
        images.failure = null
        assertEquals(1, service.removeImages())
        assertTrue(images.files.isEmpty())
        assertNull(items.findImage(imageId))
    }

    @Test
    fun `지울 때 저장소가 실패하면 정리 작업이 다시 지우므로 원인을 붙여 WARN 으로 남긴다`(output: CapturedOutput) {
        val imageId = upload()
        val itemId = save(imageId).card.itemId
        images.failure = AppException(ImageError.IMAGE_UNAVAILABLE, "status=403")

        service.delete(memberId, itemId)

        val line = output.out.lines().single { "이미지를 지우지 못해" in it }
        assertTrue(" WARN " in line, line)
        assertTrue(line.endsWith("imageId=$imageId, cause=IMAGE_UNAVAILABLE, detail=status=403"), line)
    }

    @Test
    fun `지울 때 예상하지 못한 예외는 메시지를 뺀 ERROR 로 남기고 삭제는 성공이다`(output: CapturedOutput) {
        val itemId = save(upload()).card.itemId
        images.failure = IllegalStateException("내부 메시지")

        service.delete(memberId, itemId)

        assertNotNull(items.findById(itemId)!!.deletedAt)
        assertTrue(output.out.lines().any { " ERROR " in it && "이미지를 지우지 못해" in it }, output.out)
        assertFalse("내부 메시지" in output.out, output.out)
    }

    @Test
    fun `정리 작업도 지우지 못하면 세 번에서 멈추고 ERROR 한 줄로 남긴다`(output: CapturedOutput) {
        repeat(5) { upload(seed = it + 1) }
        clock.advance(Duration.ofHours(26))
        images.failure = AppException(ImageError.IMAGE_UNAVAILABLE, "status=403")

        assertEquals(0, service.removeImages())

        assertEquals(3, images.deleteCalls)
        val line = output.out.lines().single { "쓰지 않는 이미지를 지우지 못했다" in it }
        assertTrue(" ERROR " in line, line)
        assertTrue(line.endsWith("count=3, cause=IMAGE_UNAVAILABLE, detail=status=403"), line)
    }

    @Test
    fun `지울 이미지가 많아도 정리 작업 한 번에 모두 지운다`() {
        repeat(250) { upload(seed = it + 1) }
        clock.advance(Duration.ofHours(26))

        assertEquals(250, service.removeImages())
        assertTrue(images.files.isEmpty())
    }

    @Test
    fun `정리 작업은 업로드만 하고 오래 저장하지 않은 이미지만 지우고 저장한 이미지는 둔다`() {
        val saved = upload(seed = 1)
        save(saved)
        val old = upload(seed = 2)
        clock.advance(Duration.ofHours(24))
        val recent = upload(seed = 3)

        // 24시간이 된 순간에는 담는 요청과 겹치지 않게 아직 두고, 1시간 뒤에 지운다.
        assertEquals(0, service.removeImages())
        clock.advance(Duration.ofHours(1).plusSeconds(1))
        assertEquals(1, service.removeImages())

        assertNull(items.findImage(old))
        assertNotNull(items.findImage(saved))
        assertNotNull(items.findImage(recent))
    }

    @Test
    fun `파일을 올리다 실패해도 기록이 남아 정리 작업이 치운다`() {
        images.failure = IllegalStateException("저장소 장애")
        assertFailsWith<IllegalStateException> { service.uploadImage(memberId, pngBytes()) }
        images.failure = null
        clock.advance(Duration.ofHours(26))

        assertEquals(1, service.removeImages())
    }

    @Test
    fun `목록과 현황과 상세와 정리 상태 카드가 이미지를 여는 주소를 준다`() {
        val imageId = upload()
        val itemId = putWithoutCategory(imageId)
        val url = images.viewUrl(items.findImage(imageId)!!.key)

        val listed = service.list(memberId, ItemFilter.ALL, null, 20).items.single()
        val summary = service.summary(memberId)
        val detail = service.detail(memberId, itemId)
        val import = service.importList(memberId, ImportFilter.UNCLASSIFIED, null, 20).items.single()

        assertEquals(url to url, listed.originalUrl to listed.thumbnailUrl)
        assertEquals(url to url, summary.recent.single().originalUrl to summary.unconfirmedThumbnailUrl)
        assertEquals(url to url, detail.originalUrl to detail.thumbnailUrl)
        assertEquals(Triple(ItemType.IMAGE, null, false), Triple(detail.itemType, detail.platformName, detail.linkOnly))
        assertEquals(url to ItemType.IMAGE, import.originalUrl to import.itemType)
        assertFalse(import.memoNeeded)
    }

    @Test
    fun `이미지 제목은 메모 첫 줄이고 메모를 고치면 따라 바뀌며 메모가 없으면 이미지다`() {
        val itemId = putWithoutCategory(upload())
        assertEquals(List(5) { "이미지" }, titles(itemId))

        service.writeMemo(memberId, itemId, "거실 참고 \r\n조명은 빼고")
        assertEquals(List(5) { "거실 참고" }, titles(itemId))

        service.writeMemo(memberId, itemId, null)
        assertEquals(List(5) { "이미지" }, titles(itemId))
    }

    @Test
    fun `만든 제목이 있는 이미지는 메모가 있어도 그 제목을 준다`() {
        val imageId = upload()
        val itemId = items.put(
            savedItem(memberId = memberId, imageId = imageId, title = "거실 사진", category = null, memo = "메모"),
        ).id!!

        assertEquals(List(5) { "거실 사진" }, titles(itemId))
    }

    @Test
    fun `이미지는 플랫폼 이름이 없다`() {
        val itemId = save(upload()).card.itemId

        assertNull(service.list(memberId, ItemFilter.ALL, cursor = null, size = 10).items.single().platformName)
        assertNull(service.summary(memberId).recent.single().platformName)
        assertNull(service.detail(memberId, itemId).platformName)
    }

    @Test
    fun `목록을 읽는 사이 이미지가 지워진 카드는 뺀다`() {
        val gone = upload(seed = 1)
        putWithoutCategory(gone)
        val alive = putWithoutCategory(upload(seed = 2))
        items.deleteImage(gone)

        val listed = service.list(memberId, ItemFilter.ALL, null, 20).items
        val imports = service.importList(memberId, ImportFilter.ALL, null, 20).items

        assertEquals(listOf(alive), listed.map { it.itemId })
        assertEquals(listOf(alive), imports.map { it.itemId })
    }

    @Test
    fun `채팅이 받는 요약은 살아 있는 이미지에만 주소를 준다`() {
        val alive = save(upload(seed = 1)).card
        val deleted = save(upload(seed = 2)).card.itemId
        service.delete(memberId, deleted)

        val summaries = service.summaries(listOf(alive.itemId, deleted))

        assertEquals(alive.originalUrl, summaries.getValue(alive.itemId).originalUrl)
        val gone = summaries.getValue(deleted)
        assertEquals(Triple(ItemType.IMAGE, null, true), Triple(gone.itemType, gone.originalUrl, gone.deleted))
    }

    @Test
    fun `이미지는 채팅에서 열어도 확인으로 바뀌고 어느 답변인지 남기며 링크는 그대로다`() {
        val image = save(upload()).card.itemId
        val link = items.put(savedItem(memberId = memberId)).id!!

        service.view(memberId, image, EntryPath.CHAT.name, messageId = 7)
        service.view(memberId, link, EntryPath.CHAT.name, messageId = 7)

        assertNotNull(items.findById(image)!!.confirmedAt)
        assertNull(items.findById(link)!!.confirmedAt)
        val event = events.all().single { it.eventName == BehaviorEventName.ITEM_VIEWED }
        assertEquals(mapOf<String, Any>("entryPath" to "CHAT", "messageId" to 7L), event.properties)
    }

    /** 목록 · 현황 · 상세 · 정리 상태 카드 · 채팅 요약이 주는 제목. */
    private fun titles(itemId: Long): List<String?> = listOf(
        service.list(memberId, ItemFilter.ALL, null, 20).items.single().title,
        service.summary(memberId).recent.single().title,
        service.detail(memberId, itemId).title,
        service.importList(memberId, ImportFilter.ALL, null, 20).items.single().title,
        service.summaries(listOf(itemId)).getValue(itemId).title,
    )

    /** 옛 앱이 카테고리 없이 정리를 끝낸 이미지. 컬렉션과 정리 상태 목록에 모두 보여 여러 화면을 한 번에 확인할 때 쓴다. */
    private fun putWithoutCategory(imageId: UUID): Long = items.put(
        savedItem(memberId = memberId, imageId = imageId, platform = Platform.OTHER, title = null, category = null),
    ).id!!

    private fun upload(seed: Int = 0, originalHash: String? = null): UUID = uploadBy(memberId, seed, originalHash)

    private fun uploadBy(memberId: Long, seed: Int, originalHash: String? = null): UUID =
        assertIs<ImageUploadResult.Uploaded>(
            service.uploadImage(memberId, pngBytes(seed = seed), originalHash),
        ).imageId

    private fun save(imageId: UUID, memo: String? = null) = service.saveImage(memberId, imageId.toString(), memo)

    private fun rejected(block: () -> Unit) = assertFailsWith<AppException> { block() }.errorCode

    companion object {
        private val HASH = "a".repeat(64)

        /** 한국 시간 2026-12-23(수) 12:00. */
        private val NOW = Instant.parse("2026-12-23T03:00:00Z")
        private val NEXT_MONDAY = Instant.parse("2026-12-27T15:00:00Z")
    }
}
