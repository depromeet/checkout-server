package com.depromeet.checkout.core.metric

import com.depromeet.checkout.core.common.FixedClock
import com.depromeet.checkout.core.member.ActiveMember
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class UserActiveServiceTest {
    private val repository = FakeBehaviorEventRepository()
    private val clock = FixedClock(NOW)
    private val service = newService()

    @Test
    fun `가입을 마친 회원의 그날 첫 요청을 속성 없이 남긴다`() {
        service.record(SIGNED_UP, fromShareSheet = false)

        assertEquals(listOf(BehaviorEvent(BehaviorEventName.USER_ACTIVE, MEMBER, emptyMap(), NOW)), repository.all())
    }

    @Test
    fun `같은 날 두 번째 요청부터는 남기지 않고 저장소도 부르지 않는다`() {
        service.record(SIGNED_UP, fromShareSheet = false)
        clock.advance(Duration.ofHours(1))

        repeat(3) { service.record(SIGNED_UP, fromShareSheet = false) }

        assertEquals(1, repository.all().size)
        assertEquals(1, repository.saveIfAbsentCalls)
    }

    @Test
    fun `한국 시간 자정이 지나면 다시 남긴다`() {
        clock.advance(BEFORE_KOREAN_MIDNIGHT)
        service.record(SIGNED_UP, fromShareSheet = false)
        clock.advance(Duration.ofMinutes(2))

        service.record(SIGNED_UP, fromShareSheet = false)

        assertEquals(2, repository.all().size)
    }

    @Test
    fun `회원마다 따로 남긴다`() {
        service.record(SIGNED_UP, fromShareSheet = false)

        service.record(ActiveMember(MEMBER + 1, signupCompleted = true), fromShareSheet = false)

        assertEquals(listOf(MEMBER, MEMBER + 1), repository.all().map { it.memberId })
    }

    @Test
    fun `가입을 마치지 않은 회원의 요청은 남기지 않고 가입을 마친 뒤 첫 요청부터 남긴다`() {
        service.record(ActiveMember(MEMBER, signupCompleted = false), fromShareSheet = false)
        assertTrue(repository.all().isEmpty())
        assertEquals(0, repository.saveIfAbsentCalls)

        service.record(SIGNED_UP, fromShareSheet = false)

        assertEquals(1, repository.all().size)
    }

    @Test
    fun `공유 시트의 요청은 방문으로 남기지 않고 같은 날 웹으로 들어오면 남긴다`() {
        service.record(SIGNED_UP, fromShareSheet = true)
        assertTrue(repository.all().isEmpty())
        assertEquals(0, repository.saveIfAbsentCalls)

        service.record(SIGNED_UP, fromShareSheet = false)

        assertEquals(1, repository.all().size)
    }

    @Test
    fun `서버가 다시 떠도 같은 날에는 다시 남기지 않는다`() {
        service.record(SIGNED_UP, fromShareSheet = false)

        newService().record(SIGNED_UP, fromShareSheet = false)

        assertEquals(1, repository.all().size)
    }

    @Test
    fun `기록에 실패해도 예외를 던지지 않고 다음 요청에서 다시 남긴다`() {
        repository.failing = true
        service.record(SIGNED_UP, fromShareSheet = false)
        assertTrue(repository.all().isEmpty())
        repository.failing = false

        service.record(SIGNED_UP, fromShareSheet = false)

        assertEquals(1, repository.all().size)
    }

    @Test
    fun `날짜가 바뀌면 지난 날짜에 기억해 둔 회원을 비운다`() {
        (1L..3L).forEach { service.record(ActiveMember(it, signupCompleted = true), fromShareSheet = false) }
        assertEquals(3, service.rememberedCount())
        clock.advance(Duration.ofDays(1))

        service.record(SIGNED_UP, fromShareSheet = false)

        assertEquals(1, service.rememberedCount())
    }

    private fun newService() = UserActiveService(BehaviorEventService(repository, clock), clock)

    companion object {
        private const val MEMBER = 1L
        private val SIGNED_UP = ActiveMember(MEMBER, signupCompleted = true)
        private val NOW = Instant.parse("2026-12-04T00:00:00Z")

        /** [NOW](한국 시간 09:00)에서 한국 시간 23:59 까지. */
        private val BEFORE_KOREAN_MIDNIGHT = Duration.ofHours(14).plusMinutes(59)
    }
}
