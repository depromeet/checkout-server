package com.depromeet.checkout.core.chat

import com.depromeet.checkout.core.common.KoreanDay
import java.time.Instant

/**
 * 회원의 하루 질문 한도. 하루는 한국 시간 자정에 시작한다.
 * [used] 는 그날 만든 답변 중 DONE · GENERATING 인 것의 수다. 지운 대화도 센다.
 */
data class ChatDailyLimit(val used: Int, val limit: Int, val resetAt: Instant) {
    init {
        require(used >= 0) { "쓴 질문 수는 0 이상이다" }
    }

    fun canAsk(): Boolean = used < limit

    companion object {
        const val LIMIT = 30

        /** [now] 가 속한 날의 시작 시각. 질문 수를 셀 때 이 시각 이후를 센다. */
        fun dayStart(now: Instant): Instant = KoreanDay.start(now)

        fun of(used: Int, now: Instant): ChatDailyLimit = ChatDailyLimit(used, LIMIT, KoreanDay.nextStart(now))
    }
}
