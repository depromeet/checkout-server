package com.depromeet.checkout.core.metric

import com.depromeet.checkout.core.common.FixedClock
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import java.time.Instant
import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@ExtendWith(OutputCaptureExtension::class)
class WithdrawalReasonServiceTest {
    private val repository = FakeWithdrawalReasonRepository()

    @Test
    fun `고른 사유와 한국 시간 탈퇴 날짜만 저장한다`() {
        // 한국 시간으로는 12월 5일 00:30 이다.
        val service = WithdrawalReasonService(repository, FixedClock(Instant.parse("2026-12-04T15:30:00Z")))

        service.record(listOf("OTHER"))

        assertEquals(listOf(WithdrawalReasonRecord(listOf("OTHER"), LocalDate.of(2026, 12, 5))), repository.all())
    }

    @Test
    fun `저장에 실패해도 예외를 던지지 않고 로그에 사유를 남기지 않는다`(output: CapturedOutput) {
        val service = WithdrawalReasonService(repository, FixedClock(Instant.parse("2026-12-04T00:00:00Z")))
        repository.failing = true

        service.record(listOf("CHAT_HARD_TO_FIND"))

        assertTrue("탈퇴 사유를 남기지 못했다: cause=IllegalStateException" in output.all, output.all)
        assertFalse("CHAT_HARD_TO_FIND" in output.all, output.all)
    }
}
