package com.depromeet.checkout.core.dev

import com.depromeet.checkout.core.common.KoreanDay
import com.depromeet.checkout.core.common.KoreanWeek
import org.springframework.stereotype.Service
import java.time.Clock

/** 개발용. 회원의 이번 주 저장 한도(링크 · 이미지)와 오늘 하루 한도(다시 정리 · 메모 자동 분류 · 질문)를 처음으로 되돌린다. */
@Service
class DailyLimitResetService(private val repository: DailyLimitResetRepository, private val clock: Clock) {
    fun reset(memberId: Long): DailyLimitResetResult {
        val now = clock.instant()
        return repository.reset(memberId, dayStart = KoreanDay.start(now), weekStart = KoreanWeek.start(now))
    }
}
