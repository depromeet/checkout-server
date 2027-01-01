package com.depromeet.checkout.infra.storage.postgresql.item

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.image.ImageFolder
import com.depromeet.checkout.core.image.ImageKey
import com.depromeet.checkout.core.item.AttentionGroup
import com.depromeet.checkout.core.item.ImportBatchRepository
import com.depromeet.checkout.core.item.ImportBatchRequest
import com.depromeet.checkout.core.item.ImportBatchSaveResult
import com.depromeet.checkout.core.item.ImportBatchStatus
import com.depromeet.checkout.core.item.ImportSource
import com.depromeet.checkout.core.item.ItemAttentionCounts
import com.depromeet.checkout.core.item.ItemError
import com.depromeet.checkout.core.item.ItemFailReason
import com.depromeet.checkout.core.item.ItemFilter
import com.depromeet.checkout.core.item.ItemImage
import com.depromeet.checkout.core.item.ItemLimitSettings
import com.depromeet.checkout.core.item.ItemListCondition
import com.depromeet.checkout.core.item.ItemType
import com.depromeet.checkout.core.item.ItemWriteService
import com.depromeet.checkout.core.item.ProcessStatus
import com.depromeet.checkout.core.item.ProcessingDeadline
import com.depromeet.checkout.core.item.SaveRoute
import com.depromeet.checkout.core.item.SavedItemRepository
import com.depromeet.checkout.core.item.itemService
import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobStatus
import com.depromeet.checkout.core.job.ProcessingJobRepository
import com.depromeet.checkout.core.member.MemberAccountService
import com.depromeet.checkout.core.member.MemberConsentService
import com.depromeet.checkout.core.member.MemberRepository
import com.depromeet.checkout.core.member.signUpAgreed
import com.depromeet.checkout.infra.storage.postgresql.StorageTest
import com.depromeet.checkout.infra.storage.postgresql.transactionalProxy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.config.AutowireCapableBeanFactory
import java.time.Duration
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.measureTime

/** 한 번에 담기(I-7 ~ I-9)와 모두 다시 정리(S-14)가 실제 DB 에서 되는지. 규칙 자체는 core 의 `ItemBatchSaveTest` 가 본다. */
class ItemBatchStorageTest : StorageTest() {
    @Autowired
    private lateinit var memberRepository: MemberRepository

    @Autowired
    private lateinit var savedItemRepository: SavedItemRepository

    @Autowired
    private lateinit var batchRepository: ImportBatchRepository

    @Autowired
    private lateinit var jobRepository: ProcessingJobRepository

    @Autowired
    private lateinit var beanFactory: AutowireCapableBeanFactory

    private val clock = FixedClock(NOW)

    private val service by lazy {
        val settings =
            ItemLimitSettings(
                linkWeekly = 1_000,
                retryDaily = 5,
                reclassifyDaily = 5,
                imageWeekly = 50,
                imageBatch = 20,
            )
        val deadline = ProcessingDeadline(Duration.ofMinutes(5), Duration.ofHours(1))
        itemService(
            savedItemRepository,
            memberRepository,
            jobRepository,
            settings = settings,
            deadline = deadline,
            clock = clock,
            batches = batchRepository,
            writeService = beanFactory.transactionalProxy(
                ItemWriteService(
                    memberRepository,
                    MemberConsentService(memberRepository),
                    savedItemRepository,
                    batchRepository,
                    jobRepository,
                    settings,
                    deadline,
                    MemberAccountService(memberRepository),
                    clock,
                ),
            ),
        )
    }

    @Test
    fun `이미지를 한 번에 담고 이미 담은 것 · 겹치는 것을 빼며 담은 뒤 지운 이미지가 섞이면 하나도 담지 않는다`() {
        val memberId = memberRepository.signUpAgreed("kakao-1", NOW)
        val other = memberRepository.signUpAgreed("kakao-2", NOW)
        val (first, second, same, deleted) = listOf("a", "b", "b", "c").map { uploadImage(memberId, it) }
        saveImages(other, listOf(uploadImage(other, "b")))
        assertEquals(1, saveImages(memberId, listOf(first)).batch?.totalCount)
        saveImages(memberId, listOf(deleted))
        savedItemRepository.delete(savedItemRepository.findByImageId(deleted)!!.id!!, NOW)

        val error = assertFailsWith<AppException> { saveImages(memberId, listOf(second, deleted)) }
        val result = saveImages(memberId, listOf(first, second, same))

        assertEquals(ItemError.ITEM_IMAGE_NOT_FOUND, error.errorCode)
        assertEquals(listOf(1, 2, 3), listOf(result.batch?.totalCount, result.duplicateCount, result.limit.used))
        assertEquals(ImportBatchStatus.DONE, result.batch?.status)
        assertEquals(result.batch?.batchId, savedItemRepository.findByImageId(second)?.importBatchId)
        assertNull(savedItemRepository.findByImageId(same))
    }

    private fun uploadImage(memberId: Long, content: String): UUID {
        val hash = content.repeat(64)
        val image = ItemImage(UUID.randomUUID(), memberId, ImageKey.create(ImageFolder.PHOTO), hash, NOW)
        savedItemRepository.insertImage(image)
        return image.id
    }

    private fun saveImages(memberId: Long, ids: List<UUID>) = service.saveBatch(
        memberId,
        ImportBatchRequest(
            requestId = UUID.randomUUID().toString(),
            itemType = ItemType.IMAGE,
            urls = null,
            imageIds = ids.map { it.toString() },
            source = null,
        ),
    )

    @Test
    fun `500개를 한 번에 담고 보낸 순서대로 보여 주며 50개씩 묶는다`() {
        val memberId = memberRepository.signUpAgreed("kakao-1", NOW)
        val urls = links(500)
        lateinit var result: ImportBatchSaveResult

        val took = measureTime { result = save(memberId, urls) }

        println("500개를 담는 데 걸린 시간: $took")
        assertTrue(took.inWholeSeconds < 10, "500개를 담는 데 $took 걸렸다")
        assertEquals(500, result.batch?.totalCount)
        val first = service.list(memberId, ItemFilter.ALL, null, 20, ItemListCondition(includeUnfinished = true)).items
        val items = savedItemRepository.findByIds(first.map { it.itemId }).associateBy { it.id }
        assertEquals(urls.take(20), first.map { items[it.itemId]!!.originalUrl })
        val item = items.values.first()!!
        assertEquals(
            listOf(SaveRoute.BATCH, ImportSource.NOTION, result.batch?.batchId),
            listOf(item.saveRoute, item.importSource, item.importBatchId),
        )
        val sizes = jdbcTemplate.queryForList(
            "select count(*) from processing_job group by group_id order by group_id",
            Long::class.java,
        )
        assertEquals(List(10) { 50L }, sizes)
    }

    @Test
    fun `같은 회원이 동시에 보내도 하나만 담고 나머지는 정리하는 중으로 거절한다`() {
        val memberId = memberRepository.signUpAgreed("kakao-1", NOW)

        val results = concurrently(4) { i -> save(memberId, listOf("https://example.com/$i")) }

        assertEquals(1, results.count { it is ImportBatchSaveResult })
        assertEquals(3, results.count { it == ItemError.ITEM_BATCH_IN_PROGRESS })
    }

    @Test
    fun `같은 요청을 동시에 다시 보내도 한 번만 담고 같은 기록을 준다`() {
        val memberId = memberRepository.signUpAgreed("kakao-1", NOW)
        val requestId = UUID.randomUUID()

        val results = concurrently(4) { save(memberId, links(3), requestId) }.map { it as ImportBatchSaveResult }

        assertEquals(1, results.count { it.created })
        assertEquals(1, results.map { it.batch?.batchId }.distinct().size)
        assertEquals(3, savedItemRepository.findPendingIds(memberId).size)
    }

    @Test
    fun `진행 상황을 세고 모두 끝난 뒤 확인하면 주지 않는다`() {
        val memberId = memberRepository.signUpAgreed("kakao-1", NOW)
        val batchId = save(memberId, links(3)).batch!!.batchId
        val ids = savedItemRepository.findPendingIds(memberId)
        savedItemRepository.updateProcessStatus(ids[0], ProcessStatus.DONE, null, NOW)
        savedItemRepository.failProcessing(ids[1], ItemFailReason.TEMPORARY, NOW)

        val running = assertNotNull(service.currentBatch(memberId))
        savedItemRepository.delete(ids[2], NOW)
        val done = assertNotNull(service.currentBatch(memberId))
        service.confirmBatch(memberId, batchId)

        assertEquals(ImportBatchStatus.PROCESSING to 2, running.status to running.finishedCount)
        assertEquals(ImportBatchStatus.DONE to 3, done.status to done.finishedCount)
        assertEquals(1 to 1, done.failedCount to done.attentionCount)
        assertNull(service.currentBatch(memberId))
    }

    @Test
    fun `확인이 필요한 정보를 그때 담은 것만 보여 주고 센다`() {
        val memberId = memberRepository.signUpAgreed("kakao-1", NOW)
        val other = service.save(memberId, "https://example.org/one", null).card.itemId
        savedItemRepository.failProcessing(other, ItemFailReason.TEMPORARY, NOW)
        val batchId = save(memberId, links(2)).batch!!.batchId
        savedItemRepository.findPendingIds(memberId).forEach {
            savedItemRepository.failProcessing(it, ItemFailReason.TEMPORARY, NOW)
        }

        val first = service.attention(memberId, AttentionGroup.RETRY, null, 1, batchId)
        val second = service.attention(memberId, AttentionGroup.RETRY, first.nextCursor?.encode(), 1, batchId)

        assertEquals(ItemAttentionCounts(retry = 2, memo = 0), first.counts)
        assertEquals(2, (first.items + second.items).map { it.card.itemId }.minus(other).distinct().size)
        assertNull(second.nextCursor)
        assertEquals(3, service.attention(memberId, AttentionGroup.RETRY, null, 20).items.size)
    }

    @Test
    fun `모두 다시 정리하면 몇 개든 오늘 횟수에 한 번으로 센다`() {
        val memberId = memberRepository.signUpAgreed("kakao-1", NOW)
        save(memberId, links(60))
        savedItemRepository.findPendingIds(memberId).forEach { id ->
            jobRepository.findActive(id).forEach { jobRepository.failUnfinished(it.id!!, "TEST", null, NOW) }
            savedItemRepository.failProcessing(id, ItemFailReason.TEMPORARY, NOW)
        }

        val result = service.retryAll(memberId)

        assertEquals(60 to 1, result.acceptedCount to result.retryLimit.used)
        assertEquals(1, service.limits(memberId).retry.used)
        assertEquals(0, service.retryAll(memberId).acceptedCount)
    }

    @Test
    fun `1시간 안에 시작하지 못하면 30분 뒤로 미루고 그 뒤 1시간이 지나면 정리 실패로 끝낸다`() {
        val memberId = memberRepository.signUpAgreed("kakao-1", NOW)
        save(memberId, links(1))
        val itemId = savedItemRepository.findPendingIds(memberId).single()
        clock.advance(Duration.ofHours(1))

        assertEquals(1, service.failOverdueProcessing())
        val retry = jobRepository.findActive(itemId).single()
        assertEquals(0, service.failOverdueProcessing())
        val waiting = service.currentBatch(memberId)
        clock.advance(Duration.ofMinutes(90))
        assertEquals(1, service.failOverdueProcessing())

        assertEquals(JobReason.AUTO_RETRY to JobStatus.PENDING, retry.reason to retry.status)
        assertEquals(NOW.plus(Duration.ofMinutes(90)), retry.createdAt)
        assertEquals(ImportBatchStatus.DONE to 0, waiting?.status to waiting?.failedCount)
        assertEquals(ProcessStatus.FAILED, savedItemRepository.findById(itemId)!!.processStatus)
        assertEquals(mapOf(itemId to NOW), jobRepository.findLatestAnalyzeCreatedAt(listOf(itemId)))
    }

    private fun save(memberId: Long, urls: List<String>, requestId: UUID = UUID.randomUUID()): ImportBatchSaveResult =
        service.saveBatch(
            memberId,
            ImportBatchRequest(requestId.toString(), ItemType.LINK, urls, imageIds = null, ImportSource.NOTION),
        )

    private fun links(count: Int) = (1..count).map { "https://example.com/$it" }

    /** 동시에 [count] 번 부른다. 거절은 에러 코드로 돌려준다. */
    private fun concurrently(count: Int, call: (Int) -> Any): List<Any> {
        val executor = Executors.newFixedThreadPool(count)
        return try {
            executor.invokeAll(
                (1..count).map { i ->
                    Callable {
                        try {
                            call(i)
                        } catch (e: AppException) {
                            e.errorCode
                        }
                    }
                },
            ).map { it.get(20, TimeUnit.SECONDS) }
        } finally {
            executor.shutdownNow()
        }
    }
}
