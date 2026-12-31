package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.job.JobStatus
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.llm.LlmError

/**
 * 벡터가 없거나 낡은 저장물의 벡터 작업을 예약 작업이 다시 만들어도 되는가. 계속 실패하는 저장물의 벡터를 끝없이 다시 만들어
 * 임베딩 비용을 쓰지 않게 한다. 횟수를 따로 저장하지 않고 처리 작업의 기록으로 정한다.
 */
object EmbeddingRecreation {
    /** 실패한 벡터 작업 하나 뒤에 다시 만드는 횟수. 작업 하나가 시도 3번까지 한다. 메모를 쓰거나 고치면 새로 센다. */
    const val LIMIT = 1

    /** [isAllowed] 가 보는 벡터 작업 수. 처음 실패한 작업과 다시 만든 작업이다. */
    const val HISTORY_SIZE = 1 + LIMIT

    /**
     * [latestEmbeds] 는 저장물의 끝난 벡터 작업을 나중에 만든 것부터 [HISTORY_SIZE] 개까지다.
     * 마지막 작업이 하루 한도 초과로 실패했으면 한도가 풀려도 다시 만들지 않는다. 한도로 끝난 정리도 저절로 이어 가지 않는 것과 같다.
     */
    fun isAllowed(item: SavedItem, latestEmbeds: List<ProcessingJob>): Boolean {
        val latest = latestEmbeds.firstOrNull()
        if (latest?.status == JobStatus.FAILED && latest.lastErrorCode == LlmError.LLM_LIMIT_EXCEEDED.name) return false
        val failures = latestEmbeds.takeWhile {
            it.status == JobStatus.FAILED && (item.memoWrittenAt == null || !it.createdAt.isBefore(item.memoWrittenAt))
        }
        return failures.size < HISTORY_SIZE
    }
}
