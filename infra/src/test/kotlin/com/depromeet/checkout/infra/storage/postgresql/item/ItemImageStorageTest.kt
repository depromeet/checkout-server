package com.depromeet.checkout.infra.storage.postgresql.item

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.image.ImageFolder
import com.depromeet.checkout.core.image.ImageKey
import com.depromeet.checkout.core.item.Category
import com.depromeet.checkout.core.item.CategorySource
import com.depromeet.checkout.core.item.ImageSaveOutcome
import com.depromeet.checkout.core.item.ImportBatchRepository
import com.depromeet.checkout.core.item.ItemFilter
import com.depromeet.checkout.core.item.ItemImage
import com.depromeet.checkout.core.item.ItemLimitSettings
import com.depromeet.checkout.core.item.ItemWriteService
import com.depromeet.checkout.core.item.ProcessStatus
import com.depromeet.checkout.core.item.ProcessingDeadline
import com.depromeet.checkout.core.item.SavedItem
import com.depromeet.checkout.core.item.SavedItemInsertResult
import com.depromeet.checkout.core.item.SavedItemRepository
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.job.ProcessingJobRepository
import com.depromeet.checkout.core.link.CollectLevel
import com.depromeet.checkout.core.link.Platform
import com.depromeet.checkout.core.member.MemberAccountService
import com.depromeet.checkout.core.member.MemberConsentService
import com.depromeet.checkout.core.member.MemberRepository
import com.depromeet.checkout.core.member.signUpAgreed
import com.depromeet.checkout.infra.storage.postgresql.StorageTest
import com.depromeet.checkout.infra.storage.postgresql.transactionalProxy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.config.AutowireCapableBeanFactory
import org.springframework.dao.DataIntegrityViolationException
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** 올린 이미지와 이미지 저장물의 실제 DB 쿼리 · 제약, 담기(I-11)의 동시 요청. */
class ItemImageStorageTest : StorageTest() {
    @Autowired
    private lateinit var savedItemRepository: SavedItemRepository

    @Autowired
    private lateinit var memberRepository: MemberRepository

    @Autowired
    private lateinit var batchRepository: ImportBatchRepository

    @Autowired
    private lateinit var jobRepository: ProcessingJobRepository

    @Autowired
    private lateinit var beanFactory: AutowireCapableBeanFactory

    @Test
    fun `올린 이미지를 저장하고 그대로 읽는다`() {
        val image = image()

        assertEquals(image, savedItemRepository.findImage(image.id))
        val keys = savedItemRepository.findImageKeys(listOf(image.id, UUID.randomUUID()))
        assertEquals(mapOf(image.id to image.key), keys)
    }

    @Test
    fun `이미지 저장물을 저장하고 그대로 읽는다`() {
        val image = image()

        val id = save(image, memo = "영수증")

        val expected = SavedItem.createImage(MEMBER, image.id, "영수증", NOW).copy(id = id)
        assertEquals(expected, savedItemRepository.findById(id))
        assertEquals(expected, savedItemRepository.findByImageId(image.id))
    }

    @Test
    fun `메모 없는 이미지 저장물은 AI 가 고른 기타로 저장된다`() {
        val image = image()

        val id = save(image)

        val saved = savedItemRepository.findById(id)!!
        assertEquals(Category.ETC to CategorySource.AI, saved.category to saved.categorySource)
        assertEquals(ProcessStatus.DONE, saved.processStatus)
    }

    @Test
    fun `이미지 하나로 저장물을 둘 만들 수 없다`() {
        val image = image()
        save(image)

        assertFailsWith<DataIntegrityViolationException> { save(image) }
    }

    @Test
    fun `같은 이미지는 지우지 않은 내 것 중 먼저 담은 것을 찾는다`() {
        val deleted = save(image())
        savedItemRepository.delete(deleted, NOW)
        val first = save(image())
        save(image())
        save(image(memberId = OTHER), memberId = OTHER)
        image(hash = OTHER_HASH)

        assertEquals(first, savedItemRepository.findActiveByImageHash(MEMBER, HASH)?.id)
        assertNull(savedItemRepository.findActiveByImageHash(MEMBER, OTHER_HASH))
    }

    @Test
    fun `링크와 이미지의 저장 개수를 따로 세고 지운 것도 센다`() {
        savedItemRepository.delete(save(image()), NOW)
        save(image())
        save(image(), now = NOW.minusSeconds(1))
        link()

        assertEquals(2, savedItemRepository.countImagesCreatedSince(listOf(MEMBER), NOW))
        assertEquals(1, savedItemRepository.countCreatedSince(listOf(MEMBER), NOW))
    }

    @Test
    fun `지울 이미지는 지운 저장물의 것과 기준 시각 전에 업로드만 하고 저장하지 않은 것이다`() {
        val cutoff = NOW.minusSeconds(100)
        val unsavedOld = image(createdAt = cutoff.minusSeconds(1))
        image(createdAt = cutoff)
        save(image(createdAt = cutoff.minusSeconds(50)))
        val deleted = image(createdAt = NOW)
        savedItemRepository.delete(save(deleted), NOW)

        val removable = savedItemRepository.findRemovableImages(cutoff, limit = 10)

        assertEquals(listOf(unsavedOld.id, deleted.id), removable.map { it.id })
        savedItemRepository.deleteImage(unsavedOld.id)
        savedItemRepository.deleteImage(unsavedOld.id)
        assertNull(savedItemRepository.findImage(unsavedOld.id))
    }

    @Test
    fun `컬렉션 목록과 미확인 썸네일에 이미지 저장물이 나온다`() {
        link()
        val image = image()
        val id = save(image)

        val card = savedItemRepository.findCards(MEMBER, ItemFilter.ALL, after = null, limit = 10).single()
        val summary = savedItemRepository.findCollectionSummary(MEMBER, recentLimit = 4)

        assertEquals(id to image.id, card.itemId to card.imageId)
        assertEquals(null to image.id, summary.unconfirmedThumbnailUrl to summary.unconfirmedThumbnailImageId)
        savedItemRepository.changeCategory(id, Category.PLACE, NOW)
        val category = savedItemRepository.findCategoryCounts(MEMBER, except = emptySet()).single()
        assertEquals(id, category.latestWithThumbnail?.id)
        val recent =
            savedItemRepository.findRecentWithThumbnail(MEMBER, Category.PLACE, NOW, except = emptySet(), limit = 3)
        assertEquals(listOf(id), recent.map { it.id })
    }

    @Test
    fun `같은 이미지를 동시에 담아도 저장물은 하나만 생긴다`() {
        val memberId = memberRepository.signUpAgreed("image", NOW)
        val image = image(memberId = memberId)
        val writeService = beanFactory.transactionalProxy(
            ItemWriteService(
                memberRepository,
                MemberConsentService(memberRepository),
                savedItemRepository,
                batchRepository,
                jobRepository,
                ItemLimitSettings(
                    linkWeekly = 5,
                    retryDaily = 5,
                    reclassifyDaily = 5,
                    imageWeekly = 5,
                    imageBatch = 20,
                ),
                ProcessingDeadline(Duration.ofMinutes(5), Duration.ofHours(1)),
                MemberAccountService(memberRepository),
                FixedClock(NOW),
            ),
        )

        val executor = Executors.newFixedThreadPool(4)
        val outcomes: List<ImageSaveOutcome> = try {
            executor.invokeAll(List(4) { Callable { writeService.saveImage(memberId, image.id, "메모", NOW) } })
                .map { it.get() }
        } finally {
            executor.shutdownNow()
        }

        assertEquals(1, outcomes.count { !it.alreadySaved })
        assertEquals(1, outcomes.map { it.item.id }.toSet().size)
        val job = jobRepository.findById(outcomes.mapNotNull { it.jobId }.single())!!
        assertEquals(outcomes.first().item.id to JobType.ANALYZE, job.savedItemId to job.jobType)
    }

    private fun image(memberId: Long = MEMBER, hash: String = HASH, createdAt: Instant = NOW): ItemImage = ItemImage(
        id = UUID.randomUUID(),
        memberId = memberId,
        key = ImageKey.create(ImageFolder.PHOTO),
        contentHash = hash,
        createdAt = createdAt,
    ).also { savedItemRepository.insertImage(it) }

    private fun save(image: ItemImage, memo: String? = null, memberId: Long = MEMBER, now: Instant = NOW): Long {
        val item = SavedItem.createImage(memberId, image.id, memo, now)
        return (savedItemRepository.insert(item) as SavedItemInsertResult.Inserted).id
    }

    private fun link() = savedItemRepository.insert(
        SavedItem.create(
            memberId = MEMBER,
            originalUrl = "https://example.com",
            normalizedUrl = "https://example.com",
            normalizedUrlHash = HASH,
            platform = Platform.OTHER,
            collectLevel = CollectLevel.AUTO,
            memo = null,
            now = NOW,
        ),
    )

    companion object {
        private const val MEMBER = 1L
        private const val OTHER = 2L
        private val HASH = "a".repeat(64)
        private val OTHER_HASH = "b".repeat(64)
    }
}
