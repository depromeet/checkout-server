package com.depromeet.checkout.core.llm

import java.time.Instant

/** LLM 호출 한 건의 토큰 사용량. 호출마다 따로 커밋해, 요청이 롤백돼도 쓴 토큰이 남게 한다. */
data class LlmUsage(
    val id: Long?,
    val memberId: Long,
    val purpose: LlmPurpose,
    val model: String,
    val inputTokens: Int,
    /** 임베딩은 0 이다. */
    val outputTokens: Int,
    /** 분석·임베딩 호출이면 처리 작업 ID. */
    val processingJobId: Long?,
    /** 채팅 호출(질문 벡터 포함)이면 답변 메시지 ID. */
    val chatMessageId: Long?,
    val createdAt: Instant,
) {
    init {
        require(model.isNotBlank() && model.length <= MODEL_MAX) { "모델 이름은 1~${MODEL_MAX}자다" }
        require(inputTokens >= 0 && outputTokens >= 0) { "토큰 수는 0 이상이다" }
    }

    companion object {
        const val MODEL_MAX = 50
    }
}

enum class LlmPurpose { ANALYZE, EMBED, CHAT }

/** 상한을 따로 세는 묶음. 벡터(EMBED)는 저장물과 채팅 질문이 함께 써서 [LlmPurpose] 가 아니라 답변 메시지 ID 로 가른다. */
enum class LlmUsageKind {
    /** 저장물 정리 · 분류 · 벡터 */
    ITEM,

    /** 채팅 답변과 질문 벡터 */
    CHAT,
    ;

    companion object {
        /** 저장소의 합계 조건(`chatMessageId is null`)과 같은 기준이다. 바꾸면 쿼리도 고친다. */
        fun of(chatMessageId: Long?): LlmUsageKind = if (chatMessageId == null) ITEM else CHAT
    }
}
