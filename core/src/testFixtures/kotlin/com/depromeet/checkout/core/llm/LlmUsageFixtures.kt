package com.depromeet.checkout.core.llm

/** 저장물과 채팅에 같은 상한을 주는 설정. 둘을 가르는 테스트는 [LlmUsageSettings] 를 직접 만든다. */
fun llmUsageSettings(memberDailyTokenLimit: Long, globalDailyTokenLimit: Long): LlmUsageSettings =
    LlmDailyLimit(memberDailyTokenLimit, globalDailyTokenLimit).let { LlmUsageSettings(item = it, chat = it) }
