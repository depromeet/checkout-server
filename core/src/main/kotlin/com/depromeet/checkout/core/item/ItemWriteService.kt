package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.KoreanDay
import com.depromeet.checkout.core.common.KoreanWeek
import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobType
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.job.ProcessingJobRepository
import com.depromeet.checkout.core.member.Member
import com.depromeet.checkout.core.member.MemberAccountService
import com.depromeet.checkout.core.member.MemberConsentService
import com.depromeet.checkout.core.member.MemberRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

/**
 * 저장물 변경과 그에 따른 작업을 한 트랜잭션으로 만든다. 저장(I-1)의 저장물과 첫 정리 작업, 재분류(S-9)와 다시 정리(I-3)의 작업,
 * 메모 변경(S-6)의 임베딩 · 메모 자동 분류 작업이다. [ItemService] 와 따로 둔 것은 작업 발행을 커밋 뒤에 하기 위해서다.
 * 저장 · 재분류 · 다시 정리는 회원 행의 잠금(`for update`)으로 같은 회원의 요청을 차례대로 처리해, 동시에 와도 한도를 넘지 않는다.
 */
@Service
class ItemWriteService(
    private val memberRepository: MemberRepository,
    private val consentService: MemberConsentService,
    private val savedItemRepository: SavedItemRepository,
    private val jobRepository: ProcessingJobRepository,
    private val settings: ItemLimitSettings,
    private val deadline: ProcessingDeadline,
    private val memberAccountService: MemberAccountService,
) {
    /** 판정 순서: 약관 동의(403) → 입력값(400) → 이미 저장한 링크(200) → 일주일 한도(429) → 저장(201). */
    @Transactional
    fun save(
        memberId: Long,
        url: String?,
        memo: String?,
        now: Instant,
        saveRoute: SaveRoute = SaveRoute.DIRECT,
    ): ItemSaveOutcome {
        consentService.requireAiTransferAllowedLocked(memberId)
        val link = SavedLink.of(SaveInput.extractUrl(url))
        val itemMemo = SaveInput.memo(memo)

        val used = linksSavedThisWeek(memberId, now)
        savedItemRepository.findActiveByUrlHash(memberId, link.normalizedUrlHash)
            ?.let { return ItemSaveOutcome.AlreadySaved(it, used) }
        if (used >= settings.linkWeekly) {
            throw AppException(ItemError.ITEM_SAVE_LIMIT_EXCEEDED, "memberId=$memberId, used=$used")
        }

        val item = SavedItem.create(
            memberId = memberId,
            originalUrl = link.originalUrl,
            normalizedUrl = link.normalizedUrl,
            normalizedUrlHash = link.normalizedUrlHash,
            platform = link.platform,
            collectLevel = link.collectLevel,
            memo = itemMemo,
            now = now,
            title = link.title,
            videoStartSeconds = link.videoStartSeconds,
            saveRoute = saveRoute,
        )
        val itemId = when (val inserted = savedItemRepository.insert(item)) {
            is SavedItemInsertResult.Inserted -> inserted.id
            // 회원 행을 잠가 같은 회원의 저장은 겹치지 않는다. 그래도 겹쳤다면 먼저 저장된 것을 준다.
            is SavedItemInsertResult.AlreadySaved ->
                return ItemSaveOutcome.AlreadySaved(checkNotNull(savedItemRepository.findById(inserted.id)), used)
        }
        val job =
            checkNotNull(jobRepository.create(ProcessingJob.create(itemId, JobType.ANALYZE, JobReason.INITIAL, now))) {
                "새 저장물에 진행 중인 작업이 있다 itemId=$itemId"
            }
        return ItemSaveOutcome.Saved(checkNotNull(savedItemRepository.findById(itemId)), job.id!!, used + 1)
    }

    /**
     * I-11 올린 이미지를 담는다. 판정 순서: 약관 동의(403) → 메모(400) → 이미지(400) → 이미 담은 이미지(200) → 일주일 한도(429) → 저장(201).
     * 회원 행을 잠가, 같은 회원이 같은 이미지를 동시에 담아도 저장물이 둘 생기지 않고 한도를 넘지 않는다.
     * 메모가 있으면 채팅에서 메모로 찾도록 링크처럼 처음 정리 작업을 함께 만든다. 발행은 커밋 뒤에 부르는 쪽이 한다.
     */
    @Transactional
    fun saveImage(memberId: Long, imageId: UUID?, memo: String?, now: Instant): ImageSaveOutcome {
        consentService.requireAiTransferAllowedLocked(memberId)
        val itemMemo = SaveInput.memo(memo)
        val image = imageId?.let { savedItemRepository.findImage(it) }?.takeIf { it.memberId == memberId }
            ?: throw imageNotFound(memberId, imageId)

        val used = imagesSavedThisWeek(memberId, now)
        savedItemRepository.findActiveByImageHash(memberId, image.contentHash)
            ?.let { return ImageSaveOutcome(it, alreadySaved = true, used) }
        // 담은 뒤 지운 이미지는 파일을 곧 지우므로 다시 담지 않는다.
        if (image.isExpired(now) || savedItemRepository.findByImageId(image.id) != null) {
            throw imageNotFound(memberId, imageId)
        }
        if (used >= settings.imageWeekly) {
            throw AppException(ItemError.ITEM_SAVE_LIMIT_EXCEEDED, "memberId=$memberId, used=$used")
        }

        val inserted = savedItemRepository.insert(SavedItem.createImage(memberId, image.id, itemMemo, now))
        val item = checkNotNull(savedItemRepository.findById(inserted.id))
        val jobId = itemMemo?.let {
            checkNotNull(createAnalyzeJob(inserted.id, JobReason.INITIAL, now)) {
                "새 저장물에 진행 중인 작업이 있다 itemId=${inserted.id}"
            }
        }
        return ImageSaveOutcome(item, alreadySaved = false, used + 1, jobId)
    }

    /** 이번 주(한국 시간 월요일 00:00부터)에 저장한 링크 수. 저장할 때의 한도 판정과 남은 한도(I-4)가 함께 쓴다. */
    fun linksSavedThisWeek(memberId: Long, now: Instant): Int =
        savedItemRepository.countCreatedSince(sameAccount(memberId), KoreanWeek.start(now)).toInt()

    /** 이번 주에 담은 이미지 수. [linksSavedThisWeek] 와 같은 기준이고 따로 센다. */
    fun imagesSavedThisWeek(memberId: Long, now: Instant): Int =
        savedItemRepository.countImagesCreatedSince(sameAccount(memberId), KoreanWeek.start(now)).toInt()

    private fun imageNotFound(memberId: Long, imageId: UUID?) =
        AppException(ItemError.ITEM_IMAGE_NOT_FOUND, "memberId=$memberId, imageId=$imageId")

    /**
     * S-9 재분류 작업을 만든다. 판정 순서: 약관 동의(403) → 내 저장물(404) → 재분류 대상이고 마지막 분류 뒤에 메모를 고침(409,
     * [SavedItem.canRequestReclassify]) → 이미 재분류 중(409, 상세의 재분류 중과 같은 기준)
     * → 하루 한도(429). 회원 행을 잠가 같은 회원의 재분류 요청을 차례대로 처리해, 동시에 와도 하루 한도를 넘지 않는다.
     * 받아들인 요청을 센다. 카테고리를 찾았는지와 관계없다(spec `be/api-import.md` I-4).
     */
    @Transactional
    fun reclassify(memberId: Long, itemId: Long, now: Instant): ItemReclassifyOutcome {
        val member = consentService.requireAiTransferAllowedLocked(memberId)
        val item = savedItemRepository.getMine(memberId, itemId)
        val lastClassifiedAt =
            ReclassifyTimeLimit.lastClassifiedAt(jobRepository.findLatestAnalyze(itemId), member, now)
        if (!item.canRequestReclassify(lastClassifiedAt)) {
            throw AppException(
                ItemError.ITEM_RECLASSIFY_NOT_ALLOWED,
                "savedItemId=$itemId, processStatus=${item.processStatus}, category=${item.category}, " +
                    "memoWrittenAt=${item.memoWrittenAt}, lastClassifiedAt=$lastClassifiedAt",
            )
        }
        // 진행 중인 작업이 상세 · 카드에서 재분류 중이 아니면([ReclassifyProgress]) 끝내고 새 요청을 받는다. 요청한 뒤 철회한 적이 있으면
        // 결과 없이, 5분이 지났으면 시간 초과로 끝낸다. 늦게 나온 결과는 그 작업이 버린다(`AnalyzeJobHandler`).
        jobRepository.findActiveReclassify(listOf(itemId)).forEach {
            val errorCode = when {
                ReclassifyTimeLimit.endsByWithdrawal(
                    member,
                    it.createdAt,
                    now,
                ) -> ItemJobError.RECLASSIFY_WITHDRAWN.name
                ReclassifyTimeLimit.isOver(it.createdAt, now) -> ItemJobError.RECLASSIFY_TIME_LIMIT.name
                else -> throw AppException(ItemError.ITEM_RECLASSIFY_NOT_ALLOWED, "이미 재분류하고 있다: savedItemId=$itemId")
            }
            // 0 이면 그사이 워커가 끝냈다(갱신은 워커의 커밋을 기다린다). 앞에서 읽은 저장물이 낡았을 수 있어 다시 읽는다.
            // 재분류 대상이 아니게 됐으면 409, 아직 대상이면(AI 기타) 그대로 받는다. 갱신이 영속성 컨텍스트를 비워 다시 읽으면 DB 값이다.
            val ended = jobRepository.failUnfinished(it.id!!, errorCode, null, now)
            if (ended == 0 && savedItemRepository.findById(itemId)?.canReclassify() != true) {
                throw AppException(ItemError.ITEM_RECLASSIFY_NOT_ALLOWED, "그사이 분류가 끝났다: savedItemId=$itemId")
            }
            // 시간 초과로 끝낸 재분류는 분류 중 오류라 기타로 둔다(PRD PROCESS-02). 워커의 실패 처리를 거치지 않아 여기서 둔다.
            // 직접 고른 카테고리는 덮지 않는다(조건부 UPDATE). 새 재분류가 결과를 다시 정한다.
            if (ended > 0 && errorCode == ItemJobError.RECLASSIFY_TIME_LIMIT.name) {
                savedItemRepository.fallBackToEtc(itemId, now)
            }
        }
        val used = jobRepository.countReclassifySince(sameAccount(memberId), KoreanDay.start(now)).toInt()
        if (used >= settings.reclassifyDaily) {
            throw AppException(ItemError.ITEM_RECLASSIFY_LIMIT_EXCEEDED, "memberId=$memberId, used=$used")
        }
        // 정리 완료 저장물에 다른 진행 중인 ANALYZE 작업이 있으면(유일 인덱스) 만들지 않는다.
        val jobId = createAnalyzeJob(itemId, JobReason.CATEGORY_CHANGED, now)
            ?: throw AppException(ItemError.ITEM_RECLASSIFY_NOT_ALLOWED, "진행 중인 정리 작업이 있다: savedItemId=$itemId")
        return ItemReclassifyOutcome(jobId, used + 1)
    }

    /**
     * I-3 정리 실패 저장물의 다시 정리 작업을 만든다. 카테고리가 없으면 정리 전으로 되돌리고, 카테고리가 있으면
     * ([SavedItem.keepsCollectionOnRetry]) 정리 실패 그대로 두어 컬렉션에 남긴다. 판정 순서: 약관 동의(403) → 내 저장물(404)
     * → 다시 정리할 수 없는 저장물(409, 다시 정리하는 중 포함) → 하루 한도(429). 409 · 429 는 [ItemRetryState] 의 순서를 따라 둘 다 걸리면 409 다.
     * 회원 행을 잠가 같은 회원의 다시 정리 요청을 차례대로 처리해, 동시에 와도 하루 한도를 넘지 않고 같은 저장물은 하나만 받아들인다.
     * 받아들인 요청만 센다. 워커의 자동 재시도는 같은 작업을 다시 시도하므로 세지 않는다.
     */
    @Transactional
    fun retry(memberId: Long, itemId: Long, now: Instant): ItemRetryOutcome {
        val member = consentService.requireAiTransferAllowedLocked(memberId)
        val item = savedItemRepository.getMine(memberId, itemId)
        val keep = item.keepsCollectionOnRetry()
        // 카테고리가 있는 저장물은 다시 정리하는 중이면 409 다([RetryProgress]). 철회로 결과 없이 끝날 남은 작업은 끝내고 받는다.
        val activeRetry = if (keep) jobRepository.findActiveRetry(listOf(itemId)) else emptyList()
        val requestedAt = if (keep) jobRepository.findRetryRequestedAt(item, activeRetry) else null
        val keptConsent = requestedAt != null && RetryProgress.keptConsent(requestedAt, member)
        val overdue = requestedAt != null && deadline.isOver(requestedAt, member, now)
        val retrying = keptConsent && !overdue
        val failReason = item.failReason()
        val failedAt = if (failReason == ItemFailReason.DAILY_LIMIT) {
            jobRepository.findLatestLlmLimitFailedAt(listOf(itemId))[itemId]
        } else {
            null
        }
        val used = jobRepository.countRetrySince(sameAccount(memberId), KoreanDay.start(now)).toInt()
        val state = ItemRetryState.of(
            failReason,
            ItemRetryState.failedToday(failedAt, now),
            used >= settings.retryDaily,
            retrying,
        )
        if (state in NOT_ALLOWED_STATES) {
            throw AppException(
                ItemError.ITEM_RETRY_NOT_ALLOWED,
                "savedItemId=$itemId, state=$state, failReason=$failReason",
            )
        }
        // 0 이면 그사이 워커가 끝냈다. 워커도 철회 · 5분 마감이 지난 다시 정리는 결과 없이 끝내므로 정리 실패 그대로인지만 다시 본다.
        val endCode = if (keptConsent) {
            ItemJobError.PROCESSING_TIME_LIMIT.name
        } else {
            ItemJobError.RETRY_WITHDRAWN.name
        }
        activeRetry.forEach {
            val ended = jobRepository.failUnfinished(it.id!!, endCode, null, now)
            if (ended == 0 && savedItemRepository.findById(itemId)?.keepsCollectionOnRetry() != true) {
                throw AppException(ItemError.ITEM_RETRY_NOT_ALLOWED, "그사이 다시 정리가 끝났다: savedItemId=$itemId")
            }
        }
        // 메모 자동 분류 중이면 그 분류를 끝내고 받는다(spec `be/api-import.md` I-3 은 분류 중을 409 로 두지 않는다). 정리 작업은
        // 저장물마다 하나만 진행하므로 끝낸 메모 자동 분류는 이어 가지 않는다. 고친 메모로 다시 분류하려면 메모를 다시 고친다.
        // 처음 정리 · 다시 정리 작업이 아직 끝나지 않았으면 그 작업이 결과를 덮을 수 있어 받지 않는다. 5분 마감은 저장물을 정리 실패로
        // 바꿀 때 작업도 함께 끝내므로([failOverdueProcessing], `AnalyzeJobHandler`) 마감으로 정리 실패가 된 저장물은 바로 받는다.
        val active = jobRepository.findLatestAnalyze(itemId)?.takeIf { it.status.isActive }
        if (active?.reason == JobReason.MEMO_CLASSIFY) {
            jobRepository.failUnfinished(active.id!!, ItemJobError.MEMO_CLASSIFY_SUPERSEDED.name, null, now)
        } else if (active != null) {
            throw AppException(ItemError.ITEM_RETRY_NOT_ALLOWED, "진행 중인 정리 작업이 있다: savedItemId=$itemId")
        }
        if (state == ItemRetryState.LIMIT_REACHED) {
            throw AppException(ItemError.ITEM_RETRY_LIMIT_EXCEEDED, "memberId=$memberId, used=$used")
        }
        if (!keep && savedItemRepository.resetForRetry(itemId, now) == 0) {
            throw AppException(ItemError.ITEM_RETRY_NOT_ALLOWED, "정리 실패 상태가 아니다: savedItemId=$itemId")
        }
        // 위에서 진행 중인 작업이 없음을 봤어도 유일 인덱스에 걸리면 409 이고, 되돌리기는 같은 트랜잭션이라 롤백된다.
        val jobId = createAnalyzeJob(itemId, JobReason.RETRY, now)
            ?: throw AppException(ItemError.ITEM_RETRY_NOT_ALLOWED, "진행 중인 정리 작업이 있다: savedItemId=$itemId")
        return ItemRetryOutcome(jobId, used + 1)
    }

    /** 한도를 셀 회원들. 탈퇴 뒤 같은 제공자 계정으로 다시 가입한 회원은 예전 회원의 기록도 센다([MemberAccountService]). */
    private fun sameAccount(memberId: Long): Set<Long> = memberAccountService.sameAccountMemberIds(memberId)

    /** 정리(ANALYZE) 작업을 만든다. 같은 저장물에 진행 중인 정리 작업이 있으면 null 이다. 발행은 [ItemService.enqueueAnalyze] 가 한다. */
    fun createAnalyzeJob(itemId: Long, reason: JobReason, now: Instant): Long? =
        jobRepository.create(ProcessingJob.create(itemId, JobType.ANALYZE, reason, now))?.id

    /**
     * S-6 메모를 바꾸고 임베딩 작업을 한 트랜잭션으로 등록한다. 만든 작업 ID 를 돌려준다. 대기 중인 임베딩 작업이 이미 있으면 새로 만들지 않고,
     * 그 작업이 실행될 때 최신 메모를 읽는다.
     *
     * 정리 실패 저장물에 메모를 쓰거나 고치면([SavedItem.startsMemoClassify]) 메모 자동 분류 작업도 만든다(PRD PROCESS-02).
     * 진행 중인 메모 자동 분류가 있으면 끝내고([ItemJobError.MEMO_CLASSIFY_SUPERSEDED]) 새 메모로 다시 분류한다.
     * 처음 정리 · 다시 정리 작업이 아직 끝나지 않았으면 그 작업이 결과를 덮을 수 있어 만들지 않는다.
     * 카테고리가 있는 정리 실패 저장물의 다시 정리가 이어지는 벡터 작업을 진행 중일 때도 만들지 않는다.
     *
     * 검사는 [ItemService.writeMemo] 가 먼저 한다. 그 사이 바뀌어 메모를 바꾸지 못하면 다시 읽어 판단한다.
     * 지워졌으면 404, 정리 상태가 바뀌었으면 409, 그 밖은 같은 메모를 먼저 저장한 요청이 있는 것이라 작업 없이 빈 목록이다.
     */
    @Transactional
    fun changeMemo(itemId: Long, memo: String?, now: Instant): List<Long> {
        // 진행 중인 메모 자동 분류는 메모(저장물 행)를 바꾸기 전에 끝낸다. 작업 행 → 저장물 행 순서로 잠가, 같은 순서로 잠그는
        // 작업 완료 트랜잭션(JobCompletionService → 결과 저장)과 교착되지 않게 한다.
        val before = savedItemRepository.findById(itemId)
        val ended =
            before != null &&
                before.memo != memo &&
                before.startsMemoClassify(memo) &&
                endActiveMemoClassify(itemId, now)
        if (savedItemRepository.updateMemo(itemId, memo, now) == 0) {
            // 내 저장물인지는 [ItemService.writeMemo] 가 봤다. 그사이 바뀔 수 있는 것은 삭제와 정리 상태다.
            val current = savedItemRepository.findById(itemId)?.takeIf { it.deletedAt == null }
                ?: throw AppException(ItemError.ITEM_NOT_FOUND, "savedItemId=$itemId")
            if (!current.canEditMemo()) {
                throw AppException(
                    ItemError.ITEM_MEMO_NOT_EDITABLE,
                    "savedItemId=$itemId, processStatus=${current.processStatus}",
                )
            }
            // 같은 메모를 먼저 저장한 요청의 분류를 끝냈다면 다시 넣는다.
            return if (ended &&
                current.startsMemoClassify(current.memo)
            ) {
                listOfNotNull(startMemoClassify(itemId, now))
            } else {
                emptyList()
            }
        }
        val embedJobId = jobRepository.create(
            ProcessingJob.create(itemId, JobType.EMBED, JobReason.MEMO_CHANGED, now),
        )?.id
        // 메모를 바꾼 뒤의 저장물이다. 갱신이 영속성 컨텍스트를 비워 다시 읽으면 DB 값이다.
        val item = savedItemRepository.findById(itemId)
        val classifyJobId = if (item != null &&
            item.startsMemoClassify(item.memo)
        ) {
            startMemoClassify(itemId, now)
        } else {
            null
        }
        return listOfNotNull(embedJobId, classifyJobId)
    }

    /** 진행 중인 메모 자동 분류 작업을 끝낸다. 끝냈으면 참이다. 0 건이면 그사이 워커가 끝낸 것이다. */
    private fun endActiveMemoClassify(itemId: Long, now: Instant): Boolean {
        val active = jobRepository.findLatestAnalyze(itemId)
            ?.takeIf { it.status.isActive && it.reason == JobReason.MEMO_CLASSIFY }
            ?: return false
        return jobRepository.failUnfinished(active.id!!, ItemJobError.MEMO_CLASSIFY_SUPERSEDED.name, null, now) ==
            1
    }

    /**
     * 메모 자동 분류 작업을 만든다. 처음 정리 · 다시 정리 작업이 진행 중이면 만들지 않는다. 앞에서 끝내지 못한 메모 자동 분류가 남아 있으면
     * (동시에 온 다른 메모 수정이 만든 것) 끝내고 만든다. 이 경로만 저장물 행 뒤에 작업 행을 잠근다.
     */
    private fun startMemoClassify(itemId: Long, now: Instant): Long? {
        // 카테고리가 있는 정리 실패 저장물을 다시 정리하는 중이면(벡터 단계 포함, [RetryProgress]) 만들지 않는다. 메모 자동 분류가 가장
        // 최근 정리 작업이 되면 메모 벡터 작업이 다시 정리를 마무리하지 못해(`embedFinishesProcessing`) 성공한 다시 정리가 정리 실패에 남는다.
        val latest = jobRepository.findLatestAnalyze(itemId)
        val item = savedItemRepository.findById(itemId)
        // 위의 latest 는 다시 정리 판정에 쓰지 않는다. 판정은 재료를 정해진 순서로 다시 읽고 회원을 마지막에 읽는다([isRetryInProgress]).
        if (item != null &&
            jobRepository.isRetryInProgress(item, deadline, now) { memberRepository.findById(item.memberId) }
        ) {
            return null
        }
        val active = latest?.takeIf { it.status.isActive }
        if (active != null) {
            if (active.reason != JobReason.MEMO_CLASSIFY) return null
            jobRepository.failUnfinished(active.id!!, ItemJobError.MEMO_CLASSIFY_SUPERSEDED.name, null, now)
        }
        return createAnalyzeJob(itemId, JobReason.MEMO_CLASSIFY, now)
    }

    /**
     * 정리 5분 마감([ProcessingDeadline]) 예약 작업의 저장물 하나. 처음 정리 · 다시 정리를 요청하고 마감이 지났는데 정리 완료가 아니면, 남은
     * 처음 정리 · 다시 정리 작업(정리 · 벡터)을 [ItemJobError.PROCESSING_TIME_LIMIT] 로 끝내고 저장물을 정리 실패(일시적 오류)로
     * 바꾼다. 한 트랜잭션이라 정리 실패가 된 저장물의 다시 정리(I-3)는 바로 받는다. 끝낸 작업의 늦은 결과는 차례 확인에 걸려 저장되지 않는다.
     *
     * - 정리 중: 진행 중인 작업이 없어도(작업은 끝났는데 정리 중에 남음) 대상이다
     * - 정리 전: 진행 중인 정리 작업이 있을 때만 대상이다. 없으면 동의 철회로 멈췄거나 이어 가기([resumeStalled])를 기다리는 것이다
     * - 카테고리가 있는 정리 실패: 다시 정리하는 중([RetryProgress])일 때만 대상이다. 실패 원인만 일시적 오류로 바꾸고 컬렉션에 남는다
     *
     * 외부 AI 로 보낼 수 없는 회원(철회로 멈춤)이면 대상이 아니다. 메모 변경 · 재분류 벡터 작업은 끝내지 않는다. 메모로 만든 결과라
     * 저장하고, 벡터 작업이 정리 완료로 바꾸지 않는다(`EmbedJobHandler`). 작업 행 → 저장물 행 순서로 잠가 작업 완료 트랜잭션과 순서가 같다.
     * 바꾼 것이 있을 때만 끝낸 저장물을 돌려준다.
     *
     * 카테고리가 없으면 다른 정리 실패처럼 AI 가 고른 기타로 둔다. 메모로 분류할 저장물이면([SavedItem.classifiesMemoOnFailure])
     * 메모 자동 분류 작업과 메모 벡터 작업을 함께 만든다(PRD PROCESS-02, `failAndClassifyMemo`). 마감은 작업 실패 처리를 거치지 않아
     * 여기서 만든다.
     */
    @Transactional
    fun failOverdueProcessing(itemId: Long, now: Instant): DeadlineEnded? {
        val item = savedItemRepository.findById(itemId)?.takeIf { it.deletedAt == null } ?: return null
        val member = memberRepository.findById(item.memberId)
        val active = jobRepository.findActive(itemId)
        val requestedAt = deadlineRequestedAt(item, active, member) ?: return null
        if (!deadline.isOver(requestedAt, member, now)) return null
        val processing = active.filter { it.reason.isProcessing }
        val ended = processing.count {
            jobRepository.failUnfinished(it.id!!, ItemJobError.PROCESSING_TIME_LIMIT.name, null, now) == 1
        }
        if (ended == 0 && item.processStatus == ProcessStatus.FAILED && item.failCode == ItemFailReason.TEMPORARY) {
            return null
        }
        if (savedItemRepository.failByDeadline(itemId, now) == 0) return null
        // 앞에서 읽은 저장물은 그사이 메모 · 카테고리가 바뀌었을 수 있어, 행을 잠근 뒤 다시 읽는다.
        val nextJobIds = if (savedItemRepository.findById(itemId)?.classifiesMemoOnFailure() == true) {
            listOfNotNull(
                jobRepository.create(ProcessingJob.create(itemId, JobType.ANALYZE, JobReason.MEMO_CLASSIFY, now))?.id,
                jobRepository.create(ProcessingJob.create(itemId, JobType.EMBED, JobReason.MEMO_CHANGED, now))?.id,
            )
        } else {
            emptyList()
        }
        return DeadlineEnded(itemId, item.platform, ProcessingStage.of(active), nextJobIds)
    }

    /**
     * 정리 전에 멈춘 저장물 하나의 처음 정리 작업을 만든다([ItemService.resumeStalledItems]). 이어 갈 저장물이 아니거나 진행 중인 정리 작업이
     * 있으면 null 이다.
     *
     * 저장물 행을 잠그고 정리 전인지 다시 본다. 후보를 읽은 뒤 다른 쪽이 만든 작업이 벌써 끝났으면 다시 정리하지 않으려는 것이다.
     * 진행 중인 작업이 있는지 먼저 보고 넣는다. 바로 넣으면 유일 인덱스가 작업 행을 바꾸는 중인 트랜잭션(5분 마감)을 기다리고,
     * 그 트랜잭션은 이 저장물 행을 기다려 교착된다.
     */
    @Transactional
    fun resumeStalled(itemId: Long, now: Instant): Long? {
        val item = savedItemRepository.findByIdLocked(itemId) ?: return null
        if (!item.isAlive() || item.processStatus != ProcessStatus.PENDING) return null
        if (!consentService.isAiTransferAllowed(item.memberId) || jobRepository.existsActiveAnalyze(itemId)) return null
        return createAnalyzeJob(itemId, JobReason.INITIAL, now)
    }

    /**
     * 벡터가 없거나 낡은 정리 완료 저장물 하나의 벡터 작업을 만든다([ItemService.recreateEmbeddings]). 만들지 않으면 null 이다.
     * 만들지는 [EmbeddingRecreation] 이 정한다. 저장물 행을 잠가, 예약 작업이 동시에 두 번 돌아도 뒤의 것은 앞에서 만든 작업을 보고 만들지 않는다.
     *
     * 읽는 순서를 바꾸지 않는다: 정리 작업 → 벡터 작업 → 벡터. 정리 작업이 끝나면서 벡터 작업을 만들고 벡터 작업이 끝나면서 벡터를 저장하므로,
     * 앞 단계부터 읽어야 읽는 사이 넘어가도 놓치지 않는다. 진행 중인 작업을 먼저 보고 넣는 이유는 [resumeStalled] 와 같다.
     *
     * 사유는 메모 변경과 같은 [JobReason.MEMO_CHANGED] 로 둔다. 화면 상태도, 정리 상태 카드의 요청 시각도 바꾸지 않는 벡터 작업이라 하는 일이
     * 같다. 처음 정리 · 다시 정리 사유로 만들면 사용자가 요청한 정리로 셀 수 있다.
     */
    @Transactional
    fun recreateEmbedding(itemId: Long, now: Instant): Long? {
        val item = savedItemRepository.findByIdLocked(itemId) ?: return null
        if (!item.isAlive() || item.processStatus != ProcessStatus.DONE) return null
        if (!consentService.isAiTransferAllowed(item.memberId)) return null
        if (jobRepository.existsActiveAnalyze(itemId) || jobRepository.existsActiveEmbed(itemId)) return null
        val embedding = savedItemRepository.findEmbedding(itemId)
        val embeds = jobRepository.findEmbeds(itemId)
        if (!EmbeddingRecreation.isNeeded(item, embedding, embeds)) return null
        if (!EmbeddingRecreation.isAllowed(item, embeds, now)) return null
        return jobRepository.create(ProcessingJob.create(itemId, JobType.EMBED, JobReason.MEMO_CHANGED, now))?.id
    }

    /** 탈퇴한 회원의 저장물을 지운 것까지 처리 작업과 함께 모두 없앤다. 이미 없앴으면 아무것도 하지 않는다. */
    @Transactional
    fun purge(memberId: Long) {
        // 처리 작업에는 회원 번호가 없어, 저장물을 없애기 전에 저장물 ID 로 먼저 없앤다.
        jobRepository.purge(savedItemRepository.findIdsIncludingDeleted(memberId))
        savedItemRepository.purge(memberId)
    }

    /** 5분 마감을 재는 요청 시각. 마감 대상이 아니면 null 이다([failOverdueProcessing]). */
    private fun deadlineRequestedAt(item: SavedItem, active: List<ProcessingJob>, member: Member?): Instant? =
        when (item.processStatus) {
            ProcessStatus.PROCESSING -> latestRequestedAt(item)
            ProcessStatus.PENDING -> latestRequestedAt(item).takeIf {
                active.any { it.jobType == JobType.ANALYZE && it.reason.isProcessing }
            }
            ProcessStatus.FAILED -> if (item.keepsCollectionOnRetry()) {
                jobRepository.findRetryRequestedAt(item, active.filter { it.reason == JobReason.RETRY })
                    ?.takeIf { RetryProgress.keptConsent(it, member) }
            } else {
                null
            }
            ProcessStatus.DONE -> null
        }

    /** 정리 상태 카드의 `requestedAt` 과 같은 기준이다(가장 최근 정리 작업이나 다시 동의해 다시 넣은 벡터 작업을 만든 때, 없으면 저장한 때). */
    private fun latestRequestedAt(item: SavedItem): Instant =
        jobRepository.findLatestAnalyzeCreatedAt(listOf(item.id!!))[item.id] ?: item.createdAt

    companion object {
        private val NOT_ALLOWED_STATES =
            setOf(ItemRetryState.HIDDEN, ItemRetryState.WAIT_NEXT_DAY, ItemRetryState.IN_PROGRESS)
    }
}
