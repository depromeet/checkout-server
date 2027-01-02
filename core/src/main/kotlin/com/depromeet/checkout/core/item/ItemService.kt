package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.KoreanDay
import com.depromeet.checkout.core.common.KoreanWeek
import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.common.error.CommonError
import com.depromeet.checkout.core.common.error.causeName
import com.depromeet.checkout.core.common.error.withoutForeignMessages
import com.depromeet.checkout.core.image.ImageFolder
import com.depromeet.checkout.core.image.ImageKey
import com.depromeet.checkout.core.image.ImageStorage
import com.depromeet.checkout.core.image.ImageUpload
import com.depromeet.checkout.core.image.ImageUploadMemory
import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.job.ProcessingJobRepository
import com.depromeet.checkout.core.job.ProcessingJobService
import com.depromeet.checkout.core.link.RegistrableDomains
import com.depromeet.checkout.core.member.AiTransferConsentListener
import com.depromeet.checkout.core.member.MemberAccountService
import com.depromeet.checkout.core.member.MemberConsentService
import com.depromeet.checkout.core.member.MemberRepository
import com.depromeet.checkout.core.member.MemberRetentionExpiredListener
import com.depromeet.checkout.core.metric.BehaviorEventName
import com.depromeet.checkout.core.metric.BehaviorEventService
import com.depromeet.checkout.core.metric.EntryPath
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.util.UUID

/**
 * 가져오기 API(spec `be/api-import.md`)와 컬렉션 · 저장물 상세 API(spec `be/api-collection.md`).
 *
 * 조회(S-1 · S-2 · S-3 · S-8 · S-12 · S-13 · S-15 · I-2 · I-4 · I-5 · I-6)는 외부 AI 로 보내지 않아 약관 동의를 검사하지 않는다(spec 공통 규칙, PRD COMMON-03).
 */
@Service
class ItemService(
    private val savedItemRepository: SavedItemRepository,
    private val batchRepository: ImportBatchRepository,
    private val writeService: ItemWriteService,
    private val jobService: ProcessingJobService,
    private val jobRepository: ProcessingJobRepository,
    private val limitSettings: ItemLimitSettings,
    private val domains: RegistrableDomains,
    private val memberRepository: MemberRepository,
    private val consentService: MemberConsentService,
    private val behaviorEventService: BehaviorEventService,
    private val deadline: ProcessingDeadline,
    private val memberAccountService: MemberAccountService,
    private val imageStorage: ImageStorage,
    private val uploadMemory: ImageUploadMemory,
    private val clock: Clock,
) : AiTransferConsentListener,
    MemberRetentionExpiredListener {
    /**
     * I-1 링크 저장. 저장물과 첫 정리 작업을 커밋한 뒤 작업을 발행한다.
     * 발행이 실패해도 저장은 성공이다. 발행하지 못한 작업은 재발행 예약 작업(`republishStale`)이 다시 보낸다.
     * [saveRoute] 는 새로 담을 때만 남긴다. 이미 담은 링크면 처음 담은 값을 그대로 둔다.
     */
    fun save(memberId: Long, url: String?, memo: String?, saveRoute: SaveRoute = SaveRoute.DIRECT): ItemSaveResult {
        val now = clock.instant()
        val outcome = writeService.save(memberId, url, memo, now, saveRoute)
        if (outcome is ItemSaveOutcome.Saved) publish(outcome.jobId, savedItemId = checkNotNull(outcome.item.id))
        return ItemSaveResult(
            alreadySaved = outcome is ItemSaveOutcome.AlreadySaved,
            // 이미 저장한 링크면 기존 저장물이 재분류 중이거나 다시 정리됐을 수 있어 목록과 같은 기준으로 만든다.
            card = importCards(listOf(outcome.item)).single(),
            saveLimit = linkLimit(outcome.used, now),
        )
    }

    /** I-7 링크를 한 번에 담는다([ItemWriteService.saveBatch]). 정리 작업은 차례가 되면 예약 작업이 발행한다. */
    fun saveBatch(memberId: Long, request: ImportBatchRequest): ImportBatchSaveResult {
        val now = clock.instant()
        val outcome = writeService.saveBatch(memberId, request, now)
        return ImportBatchSaveResult(
            batch = outcome.batch?.let { batchProgress(it, now) },
            created = outcome.created,
            duplicateCount = outcome.duplicateCount,
            limit = linkLimit(outcome.used, now),
        )
    }

    /** I-8 가장 최근에 한 번에 담은 것의 진행 상황. 담은 적이 없거나 결과를 확인했으면(I-9) null 이다. */
    fun currentBatch(memberId: Long): ImportBatchProgress? = batchRepository.findLatest(memberId)?.takeIf {
        it.confirmedAt == null
    }?.let { batchProgress(it, clock.instant()) }

    /** I-9 완료 배너에서 결과를 봤다. 그 뒤 I-8 이 주지 않는다. */
    fun confirmBatch(memberId: Long, batchId: Long) = writeService.confirmBatch(memberId, batchId, clock.instant())

    private fun batchProgress(batch: ImportBatch, now: Instant): ImportBatchProgress {
        val batchId = batch.id!!
        val unfinished = writeService.countUnfinished(batch, now)
        return ImportBatchProgress(
            batchId = batchId,
            itemType = batch.itemType,
            status = if (unfinished == 0) ImportBatchStatus.DONE else ImportBatchStatus.PROCESSING,
            totalCount = batch.totalCount,
            finishedCount = batch.totalCount - unfinished,
            failedCount = savedItemRepository.countFailedInBatch(batch.memberId, batchId).toInt(),
            attentionCount = savedItemRepository.countAttention(batch.memberId, batchId).total.toInt(),
            createdAt = batch.createdAt,
        )
    }

    /**
     * I-6 이미 담은 링크 확인. 요청한 순서대로 링크마다 판정한다. 같은 링크로 보는 기준은 링크 저장(I-1)과 같다([SavedLink]).
     * 외부 AI 로 보내지 않아 약관 동의를 검사하지 않고 한도에 세지 않는다. 받은 주소는 저장하지도 로그에 남기지도 않는다.
     */
    fun checkLinks(memberId: Long, urls: List<String?>): List<LinkCheckResult> {
        if (urls.size !in 1..LINK_CHECK_MAX) throw AppException(CommonError.INVALID_INPUT, "size=${urls.size}")
        val keys = urls.map(::linkKey)
        val saved = savedItemRepository.findActiveUrlHashes(memberId, keys.filterNotNull().toSet())
        val seen = mutableSetOf<String>()
        return keys.mapIndexed { index, key ->
            val status = when {
                key == null -> LinkCheckStatus.INVALID
                key in saved -> LinkCheckStatus.ALREADY_SAVED
                !seen.add(key) -> LinkCheckStatus.DUPLICATED
                else -> LinkCheckStatus.NEW
            }
            LinkCheckResult(index, status, key)
        }
    }

    /** 링크 저장(I-1)이 받지 않는 주소면 null 이다. */
    private fun linkKey(url: String?): String? = try {
        SavedLink.of(SaveInput.extractUrl(url)).normalizedUrlHash
    } catch (_: AppException) {
        null
    }

    /**
     * I-10 이미지 올리기. 저장물은 만들지 않는다. 같은 이미지를 이미 담았으면 올리지 않고 그 저장물을 준다.
     * 기록을 먼저 남기고 파일을 올린다. 올리다 실패해도 기록이 남아 정리 예약 작업([removeImages])이 치운다. 반대로 하면 아무도 모르는 파일이 남는다.
     *
     * 여러 장이 동시에 와도 메모리가 넘치지 않게, 자리를 얻은 뒤에 [read] 로 파일을 읽는다([ImageUploadMemory]). [bytes] 는 파일 크기다.
     *
     * 화면이 이미지를 줄여 올리면 같은 사진도 기기마다 파일이 달라진다. 그래서 줄이기 전 원본의 해시([originalHash])를 받으면 그 값으로 비교한다.
     */
    fun uploadImage(
        memberId: Long,
        bytes: Long,
        originalHash: String? = null,
        read: () -> ByteArray,
    ): ImageUploadResult {
        consentService.requireAiTransferAllowed(memberId)
        val checkedOriginalHash = originalHash?.let(ItemImage::checkHash)
        ImageUpload.checkSize(bytes)
        return uploadMemory.use(bytes) {
            val content = read()
            val file = ImageUpload.check(content)
            val hash = checkedOriginalHash ?: sha256(content)
            val saved = savedItemRepository.findActiveByImageHash(memberId, hash)
            if (saved != null) return@use ImageUploadResult.AlreadySaved(saved.id!!)
            val image = ItemImage(
                id = UUID.randomUUID(),
                memberId = memberId,
                key = ImageKey.create(ImageFolder.PHOTO),
                contentHash = hash,
                createdAt = clock.instant(),
            )
            savedItemRepository.insertImage(image)
            imageStorage.upload(image.key, file)
            ImageUploadResult.Uploaded(image.id)
        }
    }

    /** I-11 올린 이미지 한 장을 메모와 함께 담는다. [imageId] 가 우리가 준 모양이 아니면 없는 이미지다. */
    fun saveImage(memberId: Long, imageId: String?, memo: String?): ImageSaveResult {
        val now = clock.instant()
        val id = imageId?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        val outcome = writeService.saveImage(memberId, id, memo, now)
        outcome.jobId?.let { publish(it, savedItemId = checkNotNull(outcome.item.id)) }
        val card = withImageUrls(listOf(ItemCard.of(outcome.item))).singleOrNull()
            ?: throw AppException(ItemError.ITEM_IMAGE_NOT_FOUND, "memberId=$memberId, imageId=$id")
        return ImageSaveResult(
            alreadySaved = outcome.alreadySaved,
            card = card.withProgress(collectionProgress(memberId)),
            limit = imageLimit(outcome.used, now),
        )
    }

    /**
     * 정리 예약 작업. 지운 저장물의 이미지 · 썸네일과 업로드만 하고 저장하지 않은 이미지를 지운다. 지운 수를 돌려준다. 실패한 것은 다음에 다시 한다.
     * 여기서도 못 지우면 개인 사진이 남으므로 ERROR 다. 저장소가 멈췄으면 남은 것도 실패하므로 [IMAGE_REMOVE_MAX_FAILURES] 번 실패하면 그만한다.
     */
    fun removeImages(): Int {
        val uploadedBefore = clock.instant().minus(ItemImage.REMOVE_UNSAVED_AFTER)
        val failures = mutableListOf<Exception>()
        val removed =
            removeEach(failures, { savedItemRepository.findRemovableImages(uploadedBefore, it) }, ::removeImage) +
                removeEach(failures, savedItemRepository::findRemovableThumbnails, ::removeThumbnail)
        failures.lastOrNull()?.let {
            log.error(
                "쓰지 않는 이미지를 지우지 못했다: count={}, cause={}, detail={}",
                failures.size,
                causeName(it),
                (it as? AppException)?.detail,
                it.withoutForeignMessages(),
            )
        }
        return removed
    }

    /** [find] 가 주는 것을 다 지울 때까지 이어서 지운다. 실패는 [failures] 에 더하고, 앞선 실패까지 합쳐 상한에 이르면 멈춘다. */
    private fun <T> removeEach(
        failures: MutableList<Exception>,
        find: (limit: Int) -> List<T>,
        remove: (T) -> Unit,
    ): Int {
        var removed = 0
        while (failures.size < IMAGE_REMOVE_MAX_FAILURES) {
            val targets = find(IMAGE_REMOVE_BATCH_SIZE)
            for (target in targets) {
                try {
                    remove(target)
                    removed++
                } catch (e: Exception) {
                    failures += e
                    if (failures.size == IMAGE_REMOVE_MAX_FAILURES) break
                }
            }
            if (targets.size < IMAGE_REMOVE_BATCH_SIZE) break
        }
        return removed
    }

    /** 저장물을 지울 때 파일도 지운다. 실패해도 정리 예약 작업이 다시 지우므로 삭제는 성공이다. [idName] · [id] 는 로그에 남길 번호다. */
    private fun removeOrLeave(idName: String, id: Any, remove: () -> Unit) {
        try {
            remove()
        } catch (e: AppException) {
            log.warn(
                "이미지를 지우지 못해 정리 예약 작업에 맡긴다: {}={}, cause={}, detail={}",
                idName,
                id,
                causeName(e),
                e.detail,
            )
        } catch (e: Exception) {
            log.error("이미지를 지우지 못해 정리 예약 작업에 맡긴다: {}={}", idName, id, e.withoutForeignMessages())
        }
    }

    private fun removeThumbnail(thumbnail: ItemThumbnail) {
        imageStorage.delete(thumbnail.key)
        savedItemRepository.clearThumbnailKey(thumbnail.savedItemId)
    }

    private fun removeImage(image: ItemImage) {
        imageStorage.delete(image.key)
        savedItemRepository.deleteImage(image.id)
    }

    /** 이미지를 여는 주소. 읽는 사이 저장물을 지워 이미지가 없어졌으면 빠진다. */
    private fun imageUrls(ids: Collection<UUID>): Map<UUID, String> = if (ids.isEmpty()) {
        emptyMap()
    } else {
        savedItemRepository.findImageKeys(ids).mapValues { (_, key) -> imageStorage.viewUrl(key) }
    }

    /** 저장물의 썸네일 주소. 이미지의 주소는 [imageUrls] 로 미리 찾아 넘긴다. */
    private fun thumbnailUrl(item: SavedItem, imageUrls: Map<UUID, String>): String? =
        imageUrls[item.imageId] ?: item.shownThumbnailKey?.let(imageStorage::viewUrl) ?: item.ogImageUrl

    /** 이미지 카드와 복사해 둔 썸네일이 있는 카드에 주소를 채운다. 읽는 사이 지운 이미지의 카드는 뺀다. */
    private fun withImageUrls(cards: List<ItemCard>): List<ItemCard> {
        val urls = imageUrls(cards.mapNotNull { it.imageId })
        return cards.mapNotNull { card ->
            when {
                card.imageId != null -> urls[card.imageId]?.let { card.withImageUrl(it) }
                card.thumbnailKey != null -> card.copy(thumbnailUrl = imageStorage.viewUrl(card.thumbnailKey))
                else -> card
            }
        }
    }

    /** I-4 남은 한도. 저장은 이번 주, 다시 정리 · 재분류는 오늘 쓴 수를 센다. */
    fun limits(memberId: Long): ImportLimits {
        val now = clock.instant()
        val resetAt = KoreanDay.nextStart(now)
        return ImportLimits(
            save = linkLimit(writeService.linksSavedThisWeek(memberId, now), now),
            saveImage = imageLimit(writeService.imagesSavedThisWeek(memberId, now), now),
            retry = ItemDailyLimit(retriedToday(memberId, now), limitSettings.retryDaily, resetAt),
            reclassify = ItemDailyLimit(reclassifiedToday(memberId, now), limitSettings.reclassifyDaily, resetAt),
        )
    }

    private fun linkLimit(used: Int, now: Instant) =
        ItemDailyLimit(used, limitSettings.linkWeekly, KoreanWeek.nextStart(now))

    private fun imageLimit(used: Int, now: Instant) =
        ItemDailyLimit(used, limitSettings.imageWeekly, KoreanWeek.nextStart(now))

    /**
     * 저장물을 정리(ANALYZE) 작업에 넣고, 작업이 커밋된 뒤 발행한다. 만든 작업 ID 를 돌려준다.
     * 같은 저장물에 진행 중인 정리 작업이 있으면 만들지도 발행하지도 않고 null 이다.
     * 저장물의 화면 상태는 바꾸지 않는다. 처음 정리 · 다시 정리(INITIAL · RETRY)는 작업이 시작될 때 정리 중이 된다(`AnalyzeJobHandler`).
     *
     * 검사(약관 동의, 한도, 저장물 상태)는 부르는 쪽이 먼저 한다. 발행이 있어 트랜잭션 밖에서 부른다.
     * 트랜잭션 안에서 부르면 커밋 전에 발행돼 워커가 작업을 찾지 못하고, 재발행 예약 작업이 보낼 때까지 늦어진다.
     */
    fun enqueueAnalyze(itemId: Long, reason: JobReason): Long? =
        writeService.createAnalyzeJob(itemId, reason, clock.instant())?.also { publish(it, savedItemId = itemId) }

    /**
     * 외부 AI 전송에 다시 동의한 회원의, 정리 전(PENDING)에 멈춘 저장물을 이어서 정리한다(PRD COMMON-03). 넣은 작업 수를 돌려준다.
     * 철회 동안 정리 작업은 저장물을 정리 전에 둔 채 끝나므로(`AnalyzeJobHandler`), 정리 전 저장물마다 처음 정리 작업을 다시 넣는다.
     * 한 번에 담은 것은 담을 때처럼 묶어 보낸 순서로 차례를 기다리게 한다. 한꺼번에 발행하면 하나씩 담은 링크가 뒤로 밀린다.
     */
    fun resumePendingItems(memberId: Long): Int {
        val pending = savedItemRepository.findByIds(savedItemRepository.findPendingIds(memberId))
        val (inBatch, singles) = pending.partition { it.importBatchId != null }
        val order = compareBy<SavedItem> { it.createdAt }.thenByDescending { it.id }
        return singles.count { enqueueAnalyze(it.id!!, JobReason.INITIAL) != null } +
            writeService.resumeInGroups(inBatch.sortedWith(order).map { it.id!! }, clock.instant())
    }

    /** 약관 동의로 외부 AI 로 보낼 수 있게 된 회원의 멈춘 정리를 이어 간다. */
    override fun onAiTransferAgreed(memberId: Long) {
        resumePendingItems(memberId)
    }

    private fun reclassifiedToday(memberId: Long, now: Instant): Int =
        jobRepository.countReclassifySince(sameAccount(memberId), KoreanDay.start(now)).toInt()

    private fun retriedToday(memberId: Long, now: Instant): Int =
        jobRepository.countRetrySince(sameAccount(memberId), KoreanDay.start(now)).toInt()

    /** 하루 한도를 셀 회원들. 탈퇴 뒤 같은 제공자 계정으로 다시 가입한 회원은 예전 회원의 기록도 센다([MemberAccountService]). */
    private fun sameAccount(memberId: Long): Set<Long> = memberAccountService.sameAccountMemberIds(memberId)

    /**
     * I-3 다시 정리. 다시 정리 작업을 커밋한 뒤 발행한다. 카테고리가 없으면 저장물을 정리 전으로 되돌리고, 있으면 정리 실패 그대로 둔다.
     * 발행이 실패해도 요청은 받아들인 것이고 재발행에 맡긴다. 직접 고른 카테고리 · 메모 · version 은 그대로다.
     */
    fun retry(memberId: Long, itemId: Long): ItemRetryResult {
        val now = clock.instant()
        val outcome = writeService.retry(memberId, itemId, now)
        // 발행하면 워커가 바로 정리를 시작할 수 있어, 응답 카드(정리 전, 카테고리가 있으면 정리 실패)를 먼저 만든다.
        val item = checkNotNull(savedItemRepository.findById(itemId)) { "다시 정리한 저장물이 없다 itemId=$itemId" }
        val card = importCards(listOf(item)).single()
        publish(outcome.jobId, savedItemId = itemId)
        return ItemRetryResult(
            card = card,
            retryLimit = ItemDailyLimit(outcome.used, limitSettings.retryDaily, KoreanDay.nextStart(now)),
        )
    }

    /** S-14 모두 다시 정리([ItemWriteService.retryAll]). 정리 작업은 차례가 되면 예약 작업이 발행한다. */
    fun retryAll(memberId: Long): ItemRetryAllResult {
        val now = clock.instant()
        val outcome = writeService.retryAll(memberId, now)
        return ItemRetryAllResult(
            acceptedCount = outcome.acceptedCount,
            retryLimit = ItemDailyLimit(outcome.used, limitSettings.retryDaily, KoreanDay.nextStart(now)),
        )
    }

    private fun publish(jobId: Long, savedItemId: Long) {
        try {
            jobService.publish(jobId)
        } catch (e: Exception) {
            log.warn(
                "작업 발행 실패, 재발행에 맡긴다: jobId={}, savedItemId={}, cause={}",
                jobId,
                savedItemId,
                causeName(e),
            )
        }
    }

    /**
     * S-1 현황 카드. [includeUnfinished] 면 정리가 끝나지 않은 저장물도 함께 센다.
     *
     * 모든 값은 같은 시점의 것이어야 한다. 저장물과 처리 작업은 저장소가 달라 한 저장소의 트랜잭션으로 묶을 수 없어 여기서 묶는다.
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    fun summary(memberId: Long, includeUnfinished: Boolean = false): ItemCollectionSummary {
        val summary = savedItemRepository.findCollectionSummary(memberId, RECENT_SIZE, includeUnfinished)
        val unsettled = unsettledItems(memberId)
        val progress = collectionProgress(unsettled, memberId)
        return summary.copy(
            recent = completeCards(summary.recent, progress),
            unconfirmedThumbnailUrl = summary.unconfirmedThumbnailImageId
                ?.let { imageUrls(listOf(it))[it] }
                ?: summary.unconfirmedThumbnailKey?.let(imageStorage::viewUrl)
                ?: summary.unconfirmedThumbnailUrl,
            inProgressCount = summary.inProgressCount + progress.count - progress.waitingAutoRetry.size,
            categories = categorySummaries(
                memberId,
                fallenToEtc = unsettled.keys.filter { it.id in progress.fallenToEtc },
                includeUnfinished,
            ),
            attentionCount = savedItemRepository.countAttention(memberId).total,
        )
    }

    /** 저장소가 준 카드에 이미지 주소 · 플랫폼 이름 · 진행 상태를 채운다. 읽는 사이 지운 이미지의 카드는 뺀다. */
    private fun completeCards(cards: List<ItemCard>, progress: ItemCollectionProgress): List<ItemCard> =
        withImageUrls(cards).map { it.withPlatformName(domains).withProgress(progress) }

    /** 카테고리마다 개수와 썸네일. [fallenToEtc] 는 저장된 카테고리 대신 기타로 세고, 컬렉션에 들어갈 때만 센다. */
    private fun categorySummaries(
        memberId: Long,
        fallenToEtc: List<SavedItem>,
        includeUnfinished: Boolean,
    ): List<ItemCategorySummary> {
        val found = savedItemRepository.findCategoryCounts(memberId, except = fallenToEtc.mapNotNull { it.id }.toSet())
            .associateBy { it.category }
        val counts = categories().map { category ->
            val count = found[category] ?: ItemCategoryCount(category, count = 0, latestWithThumbnail = null)
            if (category == Category.ETC) {
                count.plus(fallenToEtc.filter { it.isInCollection(includeUnfinished) })
            } else {
                count
            }
        }
        val urls = imageUrls(counts.mapNotNull { it.latestWithThumbnail?.imageId })
        return counts.map { (category, count, latest) ->
            ItemCategorySummary(category, count, latest?.let { thumbnailUrl(it, urls) })
        }
    }

    /**
     * S-15 인사이트 한 줄. 보여 줄 카테고리가 없으면 null.
     *
     * 현황이 저장된 카테고리 대신 기타로 세는 저장물은 뺀다. 기타는 보여 주지 않으므로 더할 곳은 없다.
     * 개수와 썸네일은 같은 시점의 것이어야 해 [summary] 처럼 여기서 묶는다.
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    fun insight(memberId: Long): ItemInsight? {
        val since = clock.instant().minus(ItemInsight.PERIOD)
        val fallenToEtc = collectionProgress(memberId).fallenToEtc
        val counts = savedItemRepository.countByCategorySince(memberId, since, except = fallenToEtc)
        val category = ItemInsight.topCategory(counts) ?: return null
        val recent = savedItemRepository.findRecentWithThumbnail(
            memberId,
            category,
            since,
            except = fallenToEtc,
            limit = ItemInsight.THUMBNAIL_SIZE,
        )
        val urls = imageUrls(recent.mapNotNull { it.imageId })
        return ItemInsight(
            category = category,
            count = counts.getValue(category),
            thumbnailUrls = recent.mapNotNull { thumbnailUrl(it, urls) },
        )
    }

    /** 작업 때문에 저장된 값과 다르게 보일 수 있는 지우지 않은 내 저장물과 그 작업. */
    private fun unsettledItems(memberId: Long): Map<SavedItem, List<ProcessingJob>> {
        val jobs = jobRepository.findUnsettledByMember(memberId).groupBy { it.savedItemId }
        if (jobs.isEmpty()) return emptyMap()
        return savedItemRepository.findAllMine(memberId, jobs.keys.toList()).associateWith { jobs.getValue(it.id!!) }
    }

    /** 카드와 현황의 분류 중 · 다시 정리 중 · 기타로 볼 저장물. 상세(S-3)와 같은 판정([ReclassifyProgress], [RetryProgress])을 쓴다. */
    private fun collectionProgress(
        unsettled: Map<SavedItem, List<ProcessingJob>>,
        memberId: Long,
    ): ItemCollectionProgress {
        val now = clock.instant()
        val member = if (unsettled.isEmpty()) null else memberRepository.findById(memberId)
        // 진행 중인 정리 작업은 저장물마다 하나이고, 있으면 그것이 가장 최근 정리 작업이다.
        val reclassify = unsettled.entries.associate { (item, jobs) ->
            val latestAnalyze = jobs.filter { it.jobType == JobType.ANALYZE }.maxByOrNull { it.id!! }
            item.id!! to ReclassifyProgress.of(item, latestAnalyze, member, now)
        }
        // 다시 정리는 끝날 때까지 진행 중인 작업이 있다. 정리 작업이 끝나는 트랜잭션에서 벡터 작업을 만든다.
        val retried = unsettled.filter { (item, jobs) ->
            item.keepsCollectionOnRetry() && jobs.any { it.status.isActive }
        }
        return ItemCollectionProgress(
            classifying = reclassify.filterValues { it.inProgress }.keys,
            retrying = jobRepository.findRetriesInProgress(retried, deadline, now, member),
            fallenToEtc = unsettled.keys
                .filter { it.category != Category.ETC && reclassify[it.id]?.result == LastReclassifyResult.ERROR }
                .mapNotNull { it.id }
                .toSet(),
            waitingAutoRetry = unsettled
                .filter { (item, jobs) ->
                    item.processStatus in SavedItem.BEING_PROCESSED &&
                        jobs.any {
                            it.jobType == JobType.ANALYZE && it.reason == JobReason.AUTO_RETRY && it.countedFrom == null
                        }
                }
                .keys
                .mapNotNull { it.id }
                .toSet(),
        )
    }

    private fun collectionProgress(memberId: Long) = collectionProgress(unsettledItems(memberId), memberId)

    /**
     * S-2 목록. [cursor] 가 없으면 첫 페이지이고, 첫 페이지에만 개수를 준다. 읽는 시점은 현황([summary])과 같다.
     * 다른 조건 없이 카테고리로만 거르면 같은 includeUnfinished 로 부른 현황의 그 카테고리 개수가 센 저장물을 준다.
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    fun list(
        memberId: Long,
        filter: ItemFilter,
        cursor: String?,
        size: Int,
        condition: ItemListCondition = ItemListCondition(),
    ): ItemCardPage {
        if (size !in 1..PAGE_MAX) throw AppException(CommonError.INVALID_INPUT, "size=$size")
        val after = cursor?.let { ItemCursor.parse(it, condition) }
        val progress = collectionProgress(memberId)
        val cards = savedItemRepository.findCards(memberId, filter, after, size + 1, condition, progress.fallenToEtc)
        val page = cards.take(size)
        fun count(condition: ItemListCondition) =
            savedItemRepository.countCards(memberId, filter, condition, progress.fallenToEtc)
        return ItemCardPage(
            count = if (after == null) count(condition) else null,
            items = completeCards(page, progress),
            nextCursor = page.lastOrNull()?.takeIf { cards.size > size }
                ?.let { ItemCursor(it.savedAt, it.itemId, condition) },
            counts = if (after == null) {
                ItemListCounts(
                    link = count(condition.copy(itemType = ItemType.LINK, confirmed = null)),
                    image = count(condition.copy(itemType = ItemType.IMAGE, confirmed = null)),
                    unconfirmed = count(condition.copy(confirmed = false)),
                )
            } else {
                null
            },
        )
    }

    /**
     * S-12 카드의 정리 상태 확인. 정리가 끝난 저장물도 지금 카드로 준다. 지운 · 다른 회원의 · 없는 저장물은 뺀다. 같은 ID 는 한 번만 본다.
     * 읽는 시점은 현황([summary])과 같다. 카드는 정리 중인데 개수는 정리가 끝난 뒤의 값인 응답이 나오지 않는다.
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    fun cardStatus(memberId: Long, ids: List<Long>): ItemCardStatus {
        checkStatusIds(ids)
        val mine = savedItemRepository.findAllMine(memberId, ids.distinct())
        return ItemCardStatus(
            items = completeCards(mine.map { ItemCard.of(it) }, collectionProgress(memberId)),
            attentionCount = savedItemRepository.countAttention(memberId).total,
        )
    }

    /**
     * S-13 확인이 필요한 정보. [group] 에 드는 저장물([SavedItem.attentionGroup])을 최근 저장순으로 준다. [cursor] 가 없으면 첫 페이지이고,
     * 첫 페이지에만 두 묶음의 개수를 준다. 실패한 이유와 다시 정리할 수 있는지는 상세([detail])와 같은 판정을 쓴다.
     * 읽는 시점은 현황([summary])과 같다. [batchId] 가 있으면 그때 한 번에 담은(I-7) 것만 보고 센다.
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    fun attention(
        memberId: Long,
        group: AttentionGroup,
        cursor: String?,
        size: Int,
        batchId: Long? = null,
    ): ItemAttentionPage {
        if (size !in 1..PAGE_MAX) throw AppException(CommonError.INVALID_INPUT, "size=$size")
        val after = cursor?.let { ItemCursor.parse(it) }
        batchId?.let { writeService.getMyBatch(memberId, it) }
        val now = clock.instant()
        val found = savedItemRepository.findAttentionItems(memberId, group, after, size + 1, batchId)
        val page = found.take(size)
        val items = page.associateBy { it.id }
        val failedToday = retryFailedToday(page, now)
        val limitReached = page.any { it.failReason() != null } &&
            retriedToday(memberId, now) >= limitSettings.retryDaily
        return ItemAttentionPage(
            counts = if (after == null) savedItemRepository.countAttention(memberId, batchId) else null,
            items = completeCards(page.map { ItemCard.of(it) }, collectionProgress(memberId)).map { card ->
                val failReason = items.getValue(card.itemId).failReason()
                ItemAttention(
                    card,
                    failReason,
                    ItemRetryState.of(failReason, card.itemId in failedToday, limitReached, inProgress = card.retrying),
                )
            },
            nextCursor = page.lastOrNull()?.takeIf { found.size > size }?.let { ItemCursor(it.createdAt, it.id!!) },
        )
    }

    /** S-3 저장물 상세. 정리 상태와 관계없이 준다. 조회 기록은 남기지 않는다(S-11). */
    fun detail(memberId: Long, itemId: Long): ItemDetail {
        val item = savedItemRepository.getMine(memberId, itemId)
        val now = clock.instant()
        val imageUrl = item.imageId?.let {
            imageUrls(listOf(it))[it]
                ?: throw AppException(ItemError.ITEM_NOT_FOUND, "memberId=$memberId, savedItemId=$itemId")
        }
        // 분류 중 · 결과는 자동 분류 대상(정리가 끝났거나 실패한 미분류 · AI 기타)에서만, 재분류 횟수는 재분류 대상에서만,
        // 다시 정리 버튼은 정리 실패 저장물에서만 작업 · 횟수에 따라 갈린다. 그 밖은 조회하지 않는다.
        val classifiable = item.isAutoClassifyTarget()
        val reclassifiable = item.canReclassify()
        val failed = item.failReason() != null
        val keepsCollection = item.keepsCollectionOnRetry()
        val member = if (classifiable || keepsCollection) memberRepository.findById(memberId) else null
        val latestAnalyze = if (classifiable) jobRepository.findLatestAnalyze(itemId) else null
        return ItemDetail.of(
            item,
            domains,
            reclassify = ReclassifyProgress.of(item, latestAnalyze, member, now),
            lastClassifiedAt = if (reclassifiable) {
                ReclassifyTimeLimit.lastClassifiedAt(
                    latestAnalyze,
                    member,
                    now,
                )
            } else {
                null
            },
            reclassifyLimitReached = reclassifiable &&
                reclassifiedToday(memberId, now) >= limitSettings.reclassifyDaily,
            retryFailedToday = retryFailedToday(listOf(item), now).contains(itemId),
            retryLimitReached = failed && retriedToday(memberId, now) >= limitSettings.retryDaily,
            // 위에서 읽은 가장 최근 정리 작업은 쓰지 않는다. 다시 정리 판정은 재료를 정해진 순서로 다시 읽는다([isRetryInProgress]).
            retryInProgress = keepsCollection && jobRepository.isRetryInProgress(item, deadline, now) { member },
            imageUrl = imageUrl,
            thumbnailUrl = item.shownThumbnailKey?.let(imageStorage::viewUrl),
        )
    }

    /** S-8 고를 수 있는 카테고리. 고정 목록을 정해진 순서로 준다. */
    fun categories(): List<Category> = Category.entries

    /**
     * S-7 카테고리 직접 고르기. 처리 작업을 만들지 않고, 재분류 중에도 받는다(PRD PROCESS-02).
     * 지금 카테고리와 같으면 아무것도 바꾸지 않는다. 나중에 끝난 분석 · 재분류는 고른 값을 덮지 않는다(`AnalyzeJobHandler`).
     */
    fun chooseCategory(memberId: Long, itemId: Long, category: Category): Category {
        consentService.requireAiTransferAllowed(memberId)
        val item = savedItemRepository.getMine(memberId, itemId)
        if (!item.canChooseCategory()) {
            throw AppException(
                ItemError.ITEM_CATEGORY_NOT_EDITABLE,
                "savedItemId=$itemId, processStatus=${item.processStatus}",
            )
        }
        if (item.category == category) return category
        if (savedItemRepository.changeCategory(itemId, category, clock.instant()) == 0) {
            // 읽은 뒤에 지워졌거나(getMine 이 404) 정리 상태가 바뀌었다(409).
            val current = savedItemRepository.getMine(memberId, itemId)
            throw AppException(
                ItemError.ITEM_CATEGORY_NOT_EDITABLE,
                "savedItemId=$itemId, processStatus=${current.processStatus}",
            )
        }
        return category
    }

    /**
     * S-9 재분류 요청. 재분류 작업을 커밋한 뒤 발행한다. 발행이 실패해도 요청은 받아들인 것이고 재발행에 맡긴다.
     * 처리 상태는 정리 완료 그대로다. 재분류 작업은 화면 상태를 바꾸지 않는다(`AnalyzeJobHandler`).
     */
    fun reclassify(memberId: Long, itemId: Long): ItemReclassifyResult {
        val now = clock.instant()
        val outcome = writeService.reclassify(memberId, itemId, now)
        publish(outcome.jobId, savedItemId = itemId)
        return ItemReclassifyResult(
            reclassify = ItemReclassifyState.IN_PROGRESS,
            limit = ItemDailyLimit(outcome.used, limitSettings.reclassifyDaily, KoreanDay.nextStart(now)),
        )
    }

    /**
     * S-10 저장물 삭제. 행은 남기고 삭제 시각만 채운다. 정리 중이어도 지우고, 동의를 철회해도 지운다(외부 AI 로 보내지 않음).
     * 담은 이미지와 복사해 둔 썸네일 파일도 바로 지운다. 파일을 지우지 못해도 삭제는 성공이고 정리 예약 작업([removeImages])이 다시 지운다.
     * 이미 지운 내 저장물이면 아무것도 하지 않는다. 진행 중인 처리 작업을 끝내는 일은 워커(E4-6)가 한다.
     */
    fun delete(memberId: Long, itemId: Long) {
        val item = savedItemRepository.getMineIncludingDeleted(memberId, itemId)
        if (!item.isAlive()) return
        // 0 이면 그 사이 다른 요청이 먼저 지웠다. 결과는 같다.
        savedItemRepository.delete(itemId, clock.instant())
        item.imageId?.let(savedItemRepository::findImage)?.let { removeOrLeave("imageId", it.id) { removeImage(it) } }
        // 정리 작업이 그사이 썸네일을 적었을 수 있어 지운 뒤에 다시 읽는다.
        savedItemRepository.findById(itemId)?.thumbnailKey
            ?.let { removeOrLeave("savedItemId", itemId) { removeThumbnail(ItemThumbnail(itemId, it)) } }
    }

    /**
     * S-6 메모 쓰기 · 고치기 · 지우기. 저장한 메모를 돌려준다(앞뒤 공백을 뺀 값, 지웠으면 null).
     * 판정 순서: 약관 동의(403) → 내 저장물(404) → 길이(400) → 정리 상태(409) → 같은 값이면 그대로(200).
     * 바뀌면 메모와 임베딩 작업(정리 실패 저장물이면 메모 자동 분류 작업도, [ItemWriteService.changeMemo])을 커밋한 뒤 작업을 발행한다. 발행이 실패해도 메모는 저장된 것이고 재발행에 맡긴다.
     */
    fun writeMemo(memberId: Long, itemId: Long, memo: String?): String? {
        consentService.requireAiTransferAllowed(memberId)
        val item = savedItemRepository.getMine(memberId, itemId)
        val newMemo = SaveInput.memo(memo)
        if (!item.canEditMemo()) {
            throw AppException(
                ItemError.ITEM_MEMO_NOT_EDITABLE,
                "savedItemId=$itemId, processStatus=${item.processStatus}",
            )
        }
        if (item.memo == newMemo) return newMemo
        writeService.changeMemo(itemId, newMemo, clock.instant()).forEach { publish(it, savedItemId = itemId) }
        return newMemo
    }

    // 원문 열기 · 북마크 · 조회 기록(S-4 · S-5 · S-11)은 정리 상태와 약관 동의에 관계없이 받는다(spec 공통 규칙).
    // 트랜잭션을 걸지 않는다. 확인 · 북마크 · 본 횟수는 저마다 저장소 UPDATE 한 번이고,
    // 본 횟수를 세지 못하거나 기록이 실패해도 확인을 되돌리지 않는다.

    /**
     * S-4 원문 열기. 처음 열면 확인으로 바꾸고, 열 때마다 원문 열기 기록을 남긴다.
     * [entryPath] 는 받은 값 그대로다. 모르는 값이어도 확인은 한다([recordEntry]).
     * [messageId] 는 누른 채팅 답변의 번호다. 채팅에서 열었을 때만 기록에 넣는다. 저장물은 채팅을 참조하지 않아 내 답변인지 확인하지 않는다.
     */
    fun open(memberId: Long, itemId: Long, entryPath: String, messageId: Long? = null) {
        savedItemRepository.getMine(memberId, itemId)
        savedItemRepository.confirm(itemId, clock.instant())
        // 상세 안에서 연 원문은 상세를 열 때 이미 셌다.
        if (EntryPath.from(entryPath) == EntryPath.CHAT) savedItemRepository.addView(itemId, clock.instant())
        recordEntry(BehaviorEventName.ITEM_ORIGINAL_OPENED, memberId, itemId, entryPath, OPEN_ENTRY_PATHS, messageId)
    }

    /** S-5 북마크 켜기. 이미 켜져 있어도 성공이다. */
    fun bookmark(memberId: Long, itemId: Long) {
        savedItemRepository.getMine(memberId, itemId)
        savedItemRepository.bookmark(itemId, clock.instant())
    }

    /** S-5 북마크 끄기. 이미 꺼져 있어도 성공이다. */
    fun unbookmark(memberId: Long, itemId: Long) {
        savedItemRepository.getMine(memberId, itemId)
        savedItemRepository.unbookmark(itemId)
    }

    /**
     * S-11 조회 기록. 들어온 곳과 상관없이 본 횟수를 센다([SavedItemRepository.addView]).
     * 조회 기록은 부를 때마다 남기고, 들어온 곳이 모르는 값이거나 여기에 맞지 않는 값이면 남기지 않는다.
     * 이미지는 열 원문이 없어 상세를 열면 확인으로 바꾼다. 링크는 바꾸지 않는다.
     * 채팅에서 여는 것([EntryPath.CHAT], [messageId])은 이미지만 받는다. 링크는 채팅에서 원문(S-4)이 열린다.
     */
    fun view(memberId: Long, itemId: Long, entryPath: String, messageId: Long? = null) {
        val item = savedItemRepository.getMine(memberId, itemId)
        val isImage = item.itemType == ItemType.IMAGE
        if (isImage) savedItemRepository.confirm(itemId, clock.instant())
        savedItemRepository.addView(itemId, clock.instant())
        val accepted = if (isImage) VIEW_ENTRY_PATHS + EntryPath.CHAT else VIEW_ENTRY_PATHS
        recordEntry(BehaviorEventName.ITEM_VIEWED, memberId, itemId, entryPath, accepted, messageId)
    }

    /**
     * 이 API 에서 받는 들어온 곳이 아니면(모르는 값 포함) 기록만 건너뛴다. [messageId] 는 채팅에서 연 것만 남긴다.
     * 모르는 값은 웹이 새 화면을 먼저 낸 것일 수 있어 경고를 남긴다. 응답이 성공이라 로그가 없으면 기록이 빠지는 것을 알 수 없다.
     */
    private fun recordEntry(
        eventName: BehaviorEventName,
        memberId: Long,
        itemId: Long,
        entryPath: String,
        accepted: Set<EntryPath>,
        messageId: Long?,
    ) {
        val known = EntryPath.from(entryPath)
        if (known == null) {
            log.warn(
                "모르는 들어온 곳이라 기록을 건너뛴다: event={}, memberId={}, savedItemId={}, entryPath={}, length={}",
                eventName.code,
                memberId,
                itemId,
                EntryPath.loggable(entryPath),
                entryPath.length,
            )
            return
        }
        if (known !in accepted) return
        val answer = messageId?.takeIf { known == EntryPath.CHAT }?.let { mapOf(MESSAGE_ID to it) }.orEmpty()
        behaviorEventService.record(eventName, memberId, mapOf(ENTRY_PATH to known.name) + answer)
    }

    // 정리 상태 목록 · 확인(I-2 · I-5)은 외부 AI 로 보내지 않아 약관 동의를 검사하지 않는다(spec 공통 규칙).

    /** I-2 정리 상태 목록. 카드는 링크 저장(I-1)과 같은 [ImportCard.of] 로 만든다. [cursor] 가 없으면 첫 페이지이고, 첫 페이지에만 두 목록의 개수를 준다. */
    fun importList(memberId: Long, filter: ImportFilter, cursor: String?, size: Int): ImportCardPage {
        if (size !in 1..PAGE_MAX) throw AppException(CommonError.INVALID_INPUT, "size=$size")
        val after = cursor?.let { ItemCursor.parse(it) }
        val items = savedItemRepository.findImportItems(memberId, filter, after, size + 1)
        val page = items.take(size)
        return ImportCardPage(
            counts = if (after == null) savedItemRepository.countImportItems(memberId) else null,
            items = importCards(page),
            nextCursor = if (items.size > size) page.last().let { ItemCursor(it.createdAt, it.id!!) } else null,
        )
    }

    /**
     * I-5 정리 상태 확인. 아직 전체 목록에 있으면 카드로, 빠졌으면 완료로 준다.
     * 지운 · 다른 회원의 · 없는 저장물은 어디에도 넣지 않는다. 같은 ID 는 한 번만 본다.
     */
    fun importStatus(memberId: Long, ids: List<Long>): ImportStatus {
        checkStatusIds(ids)
        val mine = savedItemRepository.findAllMine(memberId, ids.distinct())
        val (listed, completed) = mine.partition { it.isInImportList(ImportFilter.ALL) }
        return ImportStatus(
            counts = savedItemRepository.countImportItems(memberId),
            items = importCards(listed),
            completedItemIds = completed.map { it.id!! },
        )
    }

    /** 정리 상태를 확인할 저장물 ID(S-12 · I-5)는 1 ~ [STATUS_IDS_MAX] 개다. */
    private fun checkStatusIds(ids: List<Long>) {
        if (ids.size !in 1..STATUS_IDS_MAX) throw AppException(CommonError.INVALID_INPUT, "size=${ids.size}")
        // 쿼리 `ids=1,,2`의 빈 원소는 Spring 변환이 null 로 넣는다. 타입은 null 이 아니라고 하지만 실제로 들어와, 읽다가 NPE 가 난다.
        val nullable: List<Long?> = ids
        if (nullable.contains(null)) throw AppException(CommonError.INVALID_INPUT, "ids 에 빈 원소가 있다")
    }

    /**
     * 정리 상태 카드. 재분류 중인지와 정리를 마지막으로 요청한 시각, 정리 한도로 실패한 날은 카드들의 처리 작업을 한 번에 읽어 정한다.
     * 카드는 모두 한 회원의 것이다. 오늘 다시 정리 횟수는 정리 실패 카드가 있을 때만 센다. 회원은 한 번 읽어, 재분류 중([ReclassifyProgress])과
     * 정리 상태 칩(외부 AI 로 보낼 수 있는지, [ImportCard.of])에 쓴다.
     */
    private fun importCards(items: List<SavedItem>): List<ImportCard> {
        val now = clock.instant()
        val ids = items.mapNotNull { it.id }
        // 재분류 중은 상세(S-3)와 같은 기준이다. 철회했거나 요청하고 5분이 지난 재분류는 재분류 중이 아니다([ReclassifyProgress]).
        val activeReclassify = jobRepository.findActiveReclassify(ids).associateBy { it.savedItemId }
        val member = items.firstOrNull()?.let { memberRepository.findById(it.memberId) }
        val reclassifying = items
            .filter { ReclassifyProgress.of(it, activeReclassify[it.id], member, now).inProgress }
            .mapNotNull { it.id }
            .toSet()
        val lastRequestedAt = jobRepository.findLatestAnalyzeCreatedAt(ids)
        val failedToday = retryFailedToday(items, now)
        val retryLimitReached = items.firstOrNull { it.failReason() != null }
            ?.let { retriedToday(it.memberId, now) >= limitSettings.retryDaily }
            ?: false
        val isAiTransferAllowed = member?.isAiTransferAllowed() ?: false
        // 카테고리가 있는 정리 실패 카드만 다시 정리하는 중인지 본다([RetryProgress]). 정리 상태 목록에 나오지 않아 I-3 응답 카드 하나뿐이다.
        val retrying = items.filter { it.keepsCollectionOnRetry() }.mapNotNull { item ->
            item.id?.takeIf { jobRepository.isRetryInProgress(item, deadline, now) { member } }
        }.toSet()
        val urls = imageUrls(items.mapNotNull { it.imageId })
        // 읽는 사이 지운 이미지의 카드는 뺀다.
        return items.filter { it.imageId == null || it.imageId in urls }.map {
            ImportCard.of(
                it,
                domains,
                reclassifyJobActive = it.id in reclassifying,
                lastRequestedAt = lastRequestedAt[it.id],
                retryFailedToday = it.id in failedToday,
                retryLimitReached = retryLimitReached,
                isAiTransferAllowed = isAiTransferAllowed,
                retryInProgress = it.id in retrying,
                imageUrl = urls[it.imageId],
            )
        }
    }

    /** [items] 중 정리 한도로 실패한 날이 오늘인 저장물의 ID. 정리 한도로 실패한 저장물만 처리 작업을 읽는다. */
    private fun retryFailedToday(items: List<SavedItem>, now: Instant): Set<Long> {
        val ids = items.filter { it.failReason() == ItemFailReason.DAILY_LIMIT }.mapNotNull { it.id }
        if (ids.isEmpty()) return emptySet()
        return jobRepository.findLatestLlmLimitFailedAt(ids)
            .filterValues { ItemRetryState.failedToday(it, now) }
            .keys
    }

    /**
     * 정리 5분 마감 예약 작업. 처음 정리 · 다시 정리를 요청하고 마감([ProcessingDeadline])이 지났는데 정리 완료가 아닌 저장물을 정리 실패
     * (일시적 오류)로 끝낸다([ItemWriteService.failOverdueProcessing]). 후보는 정리 중인 저장물과, 마감만큼 전에 요청한 진행 중인 정리 · 벡터
     * 작업이 있는 저장물이다. 저장물마다 따로 커밋하고, 정리 실패 직후 메모 자동 분류 작업을 만들었으면 커밋 뒤 발행한다. 끝낸 저장물 수를 돌려준다.
     *
     * 끝낸 저장물은 다른 실패와 나눠 셀 수 있게 따로 로그를 남긴다. 사용자가 저장한 내용(주소 · 메모)은 남기지 않는다.
     */
    fun failOverdueProcessing(): Int {
        val now = clock.instant()
        val candidates = (
            savedItemRepository.findProcessingIds(DEADLINE_BATCH_SIZE) +
                jobRepository.findSavedItemIdsWithActiveProcessing(
                    startedUntil = now.minus(deadline.limit),
                    requestedUntil = now.minus(deadline.startLimit),
                    limit = DEADLINE_BATCH_SIZE,
                )
            ).distinct()
        return candidates.count { itemId ->
            val ended = try {
                writeService.failOverdueProcessing(itemId, now)
            } catch (e: Exception) {
                log.warn("정리 5분 마감을 하지 못했다: savedItemId={}, cause={}", itemId, causeName(e))
                null
            }
            ended?.let {
                // 운영 경보 job-failed(user-features.yaml)가 조회한다: 문구 "정리 5분 마감으로 끝낸다".
                log.warn(
                    "정리 5분 마감으로 끝낸다: savedItemId={}, platform={}, stage={}",
                    it.savedItemId,
                    it.platform,
                    it.stage,
                )
                it.nextJobIds.forEach { jobId -> publish(jobId, savedItemId = itemId) }
            }
            ended != null
        }
    }

    /**
     * 정리 전에 멈춘 저장물을 이어 가는 예약 작업. 외부 AI 로 보낼 수 있는 회원의 정리 전 저장물 중 진행 중인 정리 작업이 없는 것의 처음 정리
     * 작업을 만들고 발행한다. 다시 동의한 기록을 커밋한 뒤 작업을 만들지 못했을 때([onAiTransferAgreed]), 사용자가 다시 동의하지 않아도
     * 챙기는 곳은 여기뿐이다. 만든 작업 수를 돌려준다.
     */
    fun resumeStalledItems(): Int = recover(savedItemRepository::findPendingIdsAfter, writeService::resumeStalled)

    /**
     * 벡터 재생성 예약 작업. 벡터가 없거나 벡터를 만든 뒤 바뀐 정리 완료 저장물의 벡터 작업을 만들고 발행한다. 만들지 않는 저장물은
     * [ItemWriteService.recreateEmbedding] 이 정한다. 만든 작업 수를 돌려준다.
     */
    fun recreateEmbeddings(): Int =
        recover(savedItemRepository::findIdsWithoutFreshEmbeddingAfter, writeService::recreateEmbedding)

    /**
     * 후보를 ID 순서로 끝까지 이어 읽으며 저장물마다 [createJob] 으로 작업을 만들고 커밋 뒤 발행한다. 철회한 회원의 저장물처럼 계속 후보로 남는 것이
     * 앞을 채워도 뒤의 저장물에 닿는다. 한 번에 [RECOVERY_BATCH_SIZE] 개까지 만들고 나머지는 다음에 만든다.
     * 저장물 하나가 실패해도 이어 가되, DB 가 멈췄으면 남은 것도 실패하므로 [RECOVERY_MAX_FAILURES] 번 실패하면 그만한다.
     */
    private fun recover(
        findIdsAfter: (afterId: Long, limit: Int) -> List<Long>,
        createJob: (itemId: Long, now: Instant) -> Long?,
    ): Int {
        var created = 0
        var failed = 0
        var afterId = 0L
        do {
            val ids = findIdsAfter(afterId, RECOVERY_BATCH_SIZE)
            for (itemId in ids) {
                afterId = itemId
                try {
                    createJob(itemId, clock.instant())?.let {
                        publish(it, savedItemId = itemId)
                        created++
                    }
                } catch (e: Exception) {
                    log.warn("멈춘 저장물의 작업을 만들지 못했다: savedItemId={}, cause={}", itemId, causeName(e))
                    failed++
                }
                if (created == RECOVERY_BATCH_SIZE || failed == RECOVERY_MAX_FAILURES) return created
            }
        } while (ids.size == RECOVERY_BATCH_SIZE)
        return created
    }

    /**
     * 탈퇴한 회원의 보관 기간이 끝나면 이미지, 저장물, 처리 작업을 모두 없앤다(PRD COMMON-04).
     * 이미지 · 썸네일 파일을 먼저 지운다. 실패하면 예외를 그대로 던져 저장물을 남기고, 다음 날 다시 지운다.
     */
    override fun onMemberRetentionExpired(memberId: Long) {
        savedItemRepository.findImagesOf(memberId).forEach { removeImage(it) }
        savedItemRepository.findThumbnailsOf(memberId).forEach { removeThumbnail(it) }
        writeService.purge(memberId)
    }

    // 아래 둘은 채팅이 저장물을 물을 때 부른다.

    /** 회원의 저장물 상태(저장물 유무, 정리 중 여부). */
    fun memberState(memberId: Long): MemberItemState = savedItemRepository.findMemberState(memberId)

    /**
     * [ids] 저장물의 지금 값. 내 저장물 찾기가 아니다. 지운 저장물도 빼지 않고 삭제 여부와 함께 준다.
     * 누구 것인지는 보지 않으므로 부르는 쪽이 자기 회원의 기록에서 얻은 ID 만 넘긴다. 행이 없는 ID 는 결과에 없다.
     */
    fun summaries(ids: Collection<Long>): Map<Long, ItemSummary> {
        val items = savedItemRepository.findByIds(ids)
        val urls = imageUrls(items.filter { it.isAlive() }.mapNotNull { it.imageId })
        // 읽는 사이 지운 이미지는 지운 저장물로 준다.
        return items
            .map { if (it.imageId == null || it.imageId in urls) it else it.copy(deletedAt = clock.instant()) }
            .map { ItemSummary.of(it, urls[it.imageId]) }
            .associateBy { it.savedItemId }
    }

    companion object {
        const val RECENT_SIZE = 4
        const val PAGE_MAX = 50
        const val STATUS_IDS_MAX = 50

        /** 이미 담은 링크 확인(I-6)에 한 번에 보낼 수 있는 링크 수. */
        const val LINK_CHECK_MAX = 1_000

        /** 정리 5분 마감 예약 작업이 한 번에 보는 후보 수(후보 종류마다). */
        private const val DEADLINE_BATCH_SIZE = 100

        /** 멈춘 저장물을 다시 챙기는 예약 작업이 한 번에 읽는 후보 수이자, 한 번 돌 때 만드는 작업 수의 상한. */
        private const val RECOVERY_BATCH_SIZE = 100

        /** 멈춘 저장물을 다시 챙기는 예약 작업이 한 번에 견디는 실패 수. */
        private const val RECOVERY_MAX_FAILURES = 3

        /** 이미지 정리 예약 작업이 한 번에 읽는 수. 다 지울 때까지 이어서 읽는다. */
        private const val IMAGE_REMOVE_BATCH_SIZE = 100

        /** 이미지 정리 예약 작업이 한 번에 견디는 실패 수. */
        private const val IMAGE_REMOVE_MAX_FAILURES = 3
        private const val ENTRY_PATH = "entryPath"
        private const val MESSAGE_ID = "messageId"
        private val OPEN_ENTRY_PATHS = setOf(EntryPath.DETAIL, EntryPath.CHAT)
        private val VIEW_ENTRY_PATHS = setOf(
            EntryPath.DASHBOARD,
            EntryPath.COLLECTION,
            EntryPath.CATEGORY,
            EntryPath.BOOKMARK,
            EntryPath.ATTENTION,
            EntryPath.DUPLICATE,
            EntryPath.IMPORT_DETAIL,
        )

        private val log = LoggerFactory.getLogger(ItemService::class.java)
    }
}
