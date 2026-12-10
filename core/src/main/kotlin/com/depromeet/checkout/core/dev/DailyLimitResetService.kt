package com.depromeet.checkout.core.dev

import com.depromeet.checkout.core.common.KoreanDay
import org.springframework.stereotype.Service
import java.time.Clock

/** 개발용. 회원의 오늘 하루 한도(링크 저장 · 다시 정리 · 재분류 · 질문)를 처음으로 되돌린다. */
@Service
class DailyLimitResetService(private val repository: DailyLimitResetRepository, private val clock: Clock) {
    fun reset(memberId: Long): DailyLimitResetResult = repository.reset(memberId, KoreanDay.start(clock.instant()))
}
