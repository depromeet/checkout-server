package com.depromeet.checkout.core.common

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

/** 한국 시간 한 주의 경계. 일주일 한도(링크 · 이미지 저장)는 매주 월요일 00:00(한국 시간)에 새로 센다. */
object KoreanWeek {
    /** [now] 가 속한 주의 시작 시각(월요일 00:00). 그 주에 쓴 개수는 이 시각 이후를 센다. */
    fun start(now: Instant): Instant = monday(now).atStartOfDay(KoreanDay.ZONE).toInstant()

    /** 다음 주의 시작 시각. 일주일 한도의 `resetAt` 이다. */
    fun nextStart(now: Instant): Instant = monday(now).plusWeeks(1).atStartOfDay(KoreanDay.ZONE).toInstant()

    private fun monday(now: Instant): LocalDate =
        KoreanDay.date(now).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
}
