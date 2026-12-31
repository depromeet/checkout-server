package com.depromeet.checkout.core.llm

/** LLM 사용량 상한. 많이 담은 날에도 채팅이 막히지 않게 저장물과 채팅을 따로 둔다(PRD 4-1 하루 한도). */
data class LlmUsageSettings(val item: LlmDailyLimit, val chat: LlmDailyLimit) {
    fun of(kind: LlmUsageKind): LlmDailyLimit = when (kind) {
        LlmUsageKind.ITEM -> item
        LlmUsageKind.CHAT -> chat
    }
}

/**
 * [LlmUsageKind] 하나의 상한. 값은 실행 모듈이 환경변수로 채운다(`docs/deployment.md` 5절).
 * 토큰 수는 입력과 출력의 합이고, 하루는 한국 시간 자정부터다.
 */
data class LlmDailyLimit(val memberDailyTokenLimit: Long, val globalDailyTokenLimit: Long) {
    init {
        require(memberDailyTokenLimit >= 1) { "사용자별 상한은 1 이상이다" }
        require(globalDailyTokenLimit >= 1) { "전체 상한은 1 이상이다" }
    }
}
