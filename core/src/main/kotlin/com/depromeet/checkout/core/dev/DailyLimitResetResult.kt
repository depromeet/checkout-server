package com.depromeet.checkout.core.dev

/** 생성 시각을 옮긴 행 수. */
data class DailyLimitResetResult(
    /** 저장물(링크 · 이미지 저장 한도). */
    val savedItems: Int,
    /** 정리 작업(다시 정리 · 메모 자동 분류 한도). */
    val processingJobs: Int,
    /** 채팅 메시지(질문 한도). */
    val chatMessages: Int,
)
