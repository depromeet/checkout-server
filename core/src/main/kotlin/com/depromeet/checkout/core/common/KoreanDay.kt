package com.depromeet.checkout.core.common

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * 한국 시간 하루의 경계. 하루 한도(저장 · 다시 정리 · 메모 자동 분류 · 질문 · LLM 사용량)는 한국 시간 자정에 새로 센다.
 */
object KoreanDay {
    val ZONE: ZoneId = ZoneId.of("Asia/Seoul")

    /** [now] 가 속한 날의 시작 시각. 그날 쓴 횟수는 이 시각 이후를 센다. */
    fun start(now: Instant): Instant = date(now).atStartOfDay(ZONE).toInstant()

    /** [now] 다음 날의 시작 시각. 하루 한도의 `resetAt` 이다. */
    fun nextStart(now: Instant): Instant = date(now).plusDays(1).atStartOfDay(ZONE).toInstant()

    /** [now] 가 속한 한국 시간 날짜. */
    fun date(now: Instant): LocalDate = now.atZone(ZONE).toLocalDate()
}
