package com.depromeet.checkout.core.metric

import com.depromeet.checkout.core.common.FixedClock
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import java.time.Duration
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@ExtendWith(OutputCaptureExtension::class)
class BehaviorEventServiceTest {
    private val repository = FakeBehaviorEventRepository()
    private val clock = FixedClock(NOW)
    private val service = BehaviorEventService(repository, clock)

    @Test
    fun `이벤트를 지금 시각으로 저장한다`() {
        service.record(BehaviorEventName.ITEM_VIEWED, MEMBER, mapOf("entryPath" to "COLLECTION"))

        assertEquals(
            listOf(BehaviorEvent(BehaviorEventName.ITEM_VIEWED, MEMBER, mapOf("entryPath" to "COLLECTION"), NOW)),
            repository.all(),
        )
    }

    @Test
    fun `저장에 실패해도 예외를 던지지 않는다`() {
        repository.failing = true

        service.record(BehaviorEventName.ITEM_VIEWED, MEMBER, mapOf("entryPath" to "COLLECTION"))

        assertTrue(repository.all().isEmpty())
    }

    @Test
    fun `저장에 실패하면 이벤트 이름과 회원 번호와 원인 종류를 스택 없이 한 줄로 남긴다`(output: CapturedOutput) {
        repository.failing = true

        service.record(BehaviorEventName.ITEM_VIEWED, MEMBER, emptyMap())

        val expected = "행동 이벤트를 남기지 못했다: event=item_viewed, memberId=$MEMBER, cause=IllegalStateException"
        assertTrue(expected in output.all, output.all)
        assertFalse("\tat " in output.all, output.all)
    }

    @Test
    fun `그날 처음이면 속성 없이 남긴다`() {
        val settled = service.recordFirstOfDay(BehaviorEventName.USER_ACTIVE, MEMBER)

        assertTrue(settled)
        assertEquals(listOf(BehaviorEvent(BehaviorEventName.USER_ACTIVE, MEMBER, emptyMap(), NOW)), repository.all())
    }

    @Test
    fun `같은 날 이미 남겼으면 다시 남기지 않는다`() {
        service.recordFirstOfDay(BehaviorEventName.USER_ACTIVE, MEMBER)
        clock.advance(Duration.ofHours(1))

        val settled = service.recordFirstOfDay(BehaviorEventName.USER_ACTIVE, MEMBER)

        assertTrue(settled)
        assertEquals(1, repository.all().size)
    }

    @Test
    fun `한국 시간 자정이 지나면 다시 남긴다`() {
        clock.advance(BEFORE_KOREAN_MIDNIGHT)
        service.recordFirstOfDay(BehaviorEventName.USER_ACTIVE, MEMBER)
        clock.advance(Duration.ofMinutes(2))

        service.recordFirstOfDay(BehaviorEventName.USER_ACTIVE, MEMBER)

        assertEquals(2, repository.all().size)
    }

    @Test
    fun `다른 회원이 남긴 것은 세지 않는다`() {
        service.recordFirstOfDay(BehaviorEventName.USER_ACTIVE, MEMBER)

        service.recordFirstOfDay(BehaviorEventName.USER_ACTIVE, MEMBER + 1)

        assertEquals(listOf(MEMBER, MEMBER + 1), repository.all().map { it.memberId })
    }

    @Test
    fun `그날 첫 이벤트 저장에 실패해도 예외를 던지지 않고 남기지 못했다고 알린다`() {
        repository.failing = true

        val settled = service.recordFirstOfDay(BehaviorEventName.USER_ACTIVE, MEMBER)

        assertFalse(settled)
        assertTrue(repository.all().isEmpty())
    }

    @Test
    fun `90일이 지난 이벤트만 지우고 딱 90일이 된 이벤트는 남긴다`() {
        val expired = NOW.minus(Duration.ofDays(90)).minusMillis(1)
        val boundary = NOW.minus(Duration.ofDays(90))
        listOf(expired, boundary, NOW).forEach {
            repository.save(BehaviorEvent(BehaviorEventName.ITEM_VIEWED, MEMBER, emptyMap(), it))
        }

        val deleted = service.deleteExpired()

        assertEquals(1, deleted)
        assertEquals(listOf(boundary, NOW), repository.all().map { it.occurredAt })
    }

    companion object {
        private const val MEMBER = 1L
        private val NOW = Instant.parse("2026-12-04T00:00:00Z")

        /** [NOW](한국 시간 09:00)에서 한국 시간 23:59 까지. */
        private val BEFORE_KOREAN_MIDNIGHT = Duration.ofHours(14).plusMinutes(59)
    }
}
