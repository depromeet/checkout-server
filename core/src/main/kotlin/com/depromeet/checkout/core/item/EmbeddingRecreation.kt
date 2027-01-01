package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.job.JobStatus
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.llm.LlmError
import java.time.Duration
import java.time.Instant

/**
 * 예약 작업이 저장물의 벡터 작업을 다시 만들지 정한다. 따로 저장하는 값 없이 벡터와 벡터 작업 기록으로 정한다.
 * 두 함수가 받는 `embeds` 는 저장물의 벡터 작업 전부이고, 나중에 만든 것부터다. 진행 중인 것은 없어야 한다.
 */
object EmbeddingRecreation {
    /** 벡터 작업이 실패한 뒤 다시 만드는 횟수. 작업 하나가 시도 3번까지 한다. 저장물이 바뀌면 새로 센다. */
    const val LIMIT = 1

    /** 마지막 실패 뒤 이만큼 지나야 다시 만든다. 짧은 장애에 다시 만드는 횟수를 다 쓰지 않게 한다. */
    val RETRY_AFTER: Duration = Duration.ofHours(1)

    /**
     * 벡터가 없거나 지금 내용과 다른가. 내용이 없는데 벡터가 남아 있는 것(메모를 지웠는데 벡터를 지우지 못함)도 그렇다.
     *
     * [SavedItem.version] 은 카테고리만 바뀌어도 오른다. 그때는 벡터 재료가 같아 외부 AI 로 다시 보내지 않는다. 재료(요약 · 메모 등)를 바꾸는
     * 일은 늘 벡터 작업을 함께 만들거나 대기 중인 작업에 맡기므로, 마지막 벡터 작업이 벡터를 저장했으면 그 뒤에 재료가 바뀐 적이 없다.
     */
    fun isNeeded(item: SavedItem, embedding: SavedItemEmbedding?, embeds: List<ProcessingJob>): Boolean = when {
        embedding == null -> item.hasEmbeddingContent()
        embedding.savedItemVersion >= item.version -> false
        else -> !savedByLastJob(embedding, embeds)
    }

    /**
     * 마지막 벡터 작업이 이 벡터를 저장했는가. 벡터 없이 끝난 작업(철회로 건너뜀 등)도 `DONE` 이라 벡터를 만든 시각을 본다. 다른 벡터 작업이
     * 겹쳐 돌았으면 누가 저장했는지 알 수 없어 아니라고 본다.
     */
    private fun savedByLastJob(embedding: SavedItemEmbedding, embeds: List<ProcessingJob>): Boolean {
        val last = embeds.firstOrNull() ?: return false
        return last.status == JobStatus.DONE &&
            !embedding.createdAt.isBefore(last.createdAt) &&
            embeds.drop(1).all { it.completedAt?.isBefore(last.createdAt) == true }
    }

    /**
     * 지금 다시 만들어도 되는가. 마지막 작업이 하루 한도 초과로 실패했으면 한도가 풀려도 다시 만들지 않는다. 한도로 끝난 정리도 저절로 이어 가지
     * 않는 것과 같다.
     *
     * 횟수는 저장물이 마지막으로 바뀐 뒤([SavedItem.updatedAt]) 이어서 실패한 작업으로 센다. 메모를 지운 때는 메모 시각에 남지 않아 이 값을 쓴다.
     * 정리 완료 저장물의 벡터 작업은 이 값을 바꾸지 않으므로 다시 만드는 일이 끝없이 이어지지 않는다. 카테고리를 바꿔도 새로 세는데,
     * 그때는 처음 실패한 작업이 빠져 한 번 더 만들 수 있다.
     */
    fun isAllowed(item: SavedItem, embeds: List<ProcessingJob>, now: Instant): Boolean {
        val last = embeds.firstOrNull()?.takeIf { it.status == JobStatus.FAILED } ?: return true
        if (last.lastErrorCode == LlmError.LLM_LIMIT_EXCEEDED.name) return false
        if (now.isBefore((last.completedAt ?: last.statusChangedAt).plus(RETRY_AFTER))) return false
        val failures = embeds.takeWhile { it.status == JobStatus.FAILED && !it.createdAt.isBefore(item.updatedAt) }
        return failures.size <= LIMIT
    }
}
