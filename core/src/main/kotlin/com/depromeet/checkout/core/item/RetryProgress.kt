package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.job.JobReason
import com.depromeet.checkout.core.job.JobStatus
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.job.ProcessingJobRepository
import com.depromeet.checkout.core.member.Member
import java.time.Instant

/**
 * 카테고리가 있는 정리 실패 저장물([SavedItem.keepsCollectionOnRetry])의 다시 정리(I-3) 진행 상태. 상세(S-3) `retry` 의 `IN_PROGRESS`,
 * 정리 상태 카드의 `retryable`, 다시 정리(I-3)의 409, 다시 정리 중 메모 자동 분류를 만들지 않는 것이 같은 기준을 쓴다
 * (PRD 4-1 '정리 실패 · 카테고리 있음' 버튼 로딩, spec `be/api-collection.md` S-3 `retry`).
 *
 * 다시 정리(RETRY)의 정리 · 벡터 작업이 진행 중이거나, 가장 최근 정리 작업이 끝난(DONE) 다시 정리이고 벡터 작업이 진행 중이면 다시
 * 정리가 이어지는 중이다. 벡터 작업은 사유를 가리지 않는다. 다시 정리의 벡터 작업이 대기 중인 메모 벡터 작업에 막혀 만들어지지 않으면 그 메모 벡터
 * 작업이 다시 정리를 마무리하기 때문이다(`embedFinishesProcessing`).
 *
 * 정리 마감([ProcessingDeadline])이 지났으면 정리 실패(일시적 오류)로 끝난 것이라 다시 정리하는 중이 아니다.
 *
 * 다시 정리를 요청한 뒤 외부 AI 전송 동의를 철회한 적이 있으면 다시 동의했어도 결과 없이 끝날 다시 정리라 다시 정리하는 중이 아니다
 * (PRD COMMON-03). 워커도 같은 기준으로 결과 없이 끝내거나 마무리하지 않는다(`AnalyzeJobHandler`, `EmbedJobHandler`).
 */
object RetryProgress {
    /**
     * 이어지는 다시 정리를 처음 요청한 작업. 없으면 null 이다. 요청 시각과 5분을 세는 시각을 이 작업에서 읽는다. [activeRetry] 는 진행 중인 다시 정리 작업, [latestAnalyze] 는 저장물의
     * 가장 최근 정리 작업, [embedActive] 는 진행 중인 벡터 작업이 있는지다. 동의는 보지 않는다.
     *
     * 세 재료는 잠그지 않고 따로 읽으므로 이 순서로 읽어야 한다: [activeRetry] → [latestAnalyze] → [embedActive].
     * 다시 정리는 "다시 정리 작업 진행 중 → 정리 작업 DONE + 벡터 작업 진행 중 → 끝" 한 방향으로만 넘어가서, 앞 단계를 먼저 읽으면
     * 읽는 사이 다음 단계로 넘어가도 앞에서 못 본 단계를 뒤에서 본다. [latestAnalyze] 를 먼저 읽으면 정리 작업이 DONE 이 되기 전의
     * 값을 읽고 끝난 뒤에 [activeRetry] 를 읽어 둘 다 놓친다. 다른 판정(자동 분류)을 위해 앞서 읽어 둔 [latestAnalyze] 를 넘기지 않는다.
     */
    fun request(
        item: SavedItem,
        activeRetry: List<ProcessingJob>,
        latestAnalyze: ProcessingJob?,
        embedActive: Boolean,
    ): ProcessingJob? {
        if (!item.keepsCollectionOnRetry()) return null
        val active = activeRetry.filter { it.savedItemId == item.id && it.reason == JobReason.RETRY }
        val handedOver = latestAnalyze?.takeIf {
            it.reason == JobReason.RETRY && it.status == JobStatus.DONE && embedActive
        }
        return (active + listOfNotNull(handedOver)).minByOrNull { it.createdAt }
    }

    /** 다시 정리를 요청한([request]) 때부터 지금까지 외부 AI 전송 동의를 줄곧 유지했는가. */
    fun keptConsent(request: ProcessingJob, member: Member?): Boolean =
        member?.keptAiTransferConsent(request.createdAt, null) == true
}

/**
 * 이어지는 다시 정리를 처음 요청한 작업([RetryProgress.request]). 없으면 null 이다. 동의는 보지 않는다.
 * [RetryProgress.request] 가 정한 순서를 지키려고 가장 최근 정리 작업과 벡터 작업은 [activeRetry] 를 받은 뒤에 이 함수가 직접 읽는다.
 * [activeRetry] 는 부르는 쪽이 이 함수를 부르기 전에 읽은 진행 중인 다시 정리 작업이다(앞 단계라 먼저 읽어도 된다).
 */
internal fun ProcessingJobRepository.findRetryRequest(
    item: SavedItem,
    activeRetry: List<ProcessingJob>,
): ProcessingJob? {
    val itemId = item.id!!
    val latestAnalyze = findLatestAnalyze(itemId)
    val embedActive = existsActiveEmbed(itemId)
    return RetryProgress.request(item, activeRetry, latestAnalyze, embedActive)
}

/**
 * 다시 정리하는 중인가. 이어지는 다시 정리가 있고 그 요청부터 지금까지 동의를 유지했어야 하고, 정리 마감([ProcessingDeadline])이
 * 지나지 않았어야 한다. 마감이 지난 다시 정리는 정리 실패(일시적 오류)로 끝난 것이다.
 *
 * 진행 중인 다시 정리 작업을 먼저 읽고 [findRetryRequest] 로 나머지를 읽은 뒤, 이어지는 다시 정리가 있을 때만 [member] 를 부른다.
 * 회원이 없으면 아니다.
 * 회원을 언제 읽는지는 부르는 쪽이 정한다. 메모 자동 분류 시작은 [member] 안에서 읽어 작업보다 나중에 읽는다. 상세 · 정리 상태 카드는
 * 다른 판정에도 쓰려고 앞서 읽은 회원을 넘긴다. 그 사이 철회했으면 그 응답 한 번만 다시 정리하는 중으로 보이고 다음 조회에서 풀린다.
 */
internal fun ProcessingJobRepository.isRetryInProgress(
    item: SavedItem,
    deadline: ProcessingDeadline,
    now: Instant,
    member: () -> Member?,
): Boolean {
    val request = findRetryRequest(item, findActiveRetry(listOf(item.id!!))) ?: return false
    val requester = member()
    return RetryProgress.keptConsent(request, requester) && !deadline.isOver(request, requester, now)
}

/**
 * [activeJobs] 의 저장물 중 다시 정리하는 중인 것의 ID. 판정은 [isRetryInProgress] 와 같고, 저장물이 몇 개든 쿼리 수가 같다.
 * [activeJobs] 는 저장물과 이 함수를 부르기 전에 읽은 그 진행 중인 작업이다. 나머지는 [RetryProgress.request] 가 정한 순서로 여기서 읽는다.
 */
internal fun ProcessingJobRepository.findRetriesInProgress(
    activeJobs: Map<SavedItem, List<ProcessingJob>>,
    deadline: ProcessingDeadline,
    now: Instant,
    member: Member?,
): Set<Long> {
    if (activeJobs.isEmpty()) return emptySet()
    val ids = activeJobs.keys.map { it.id!! }
    val latestAnalyze = findLatestAnalyzes(ids).associateBy { it.savedItemId }
    val embedActive = findWithActiveEmbed(ids)
    return activeJobs.filter { (item, jobs) ->
        val activeRetry = jobs.filter { it.status.isActive }
        RetryProgress.request(item, activeRetry, latestAnalyze[item.id], item.id in embedActive)
            ?.let { RetryProgress.keptConsent(it, member) && !deadline.isOver(it, member, now) } == true
    }.keys.map { it.id!! }.toSet()
}
