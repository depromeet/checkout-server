package com.depromeet.checkout.core.llm

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.member.FakeMemberRepository
import com.depromeet.checkout.core.member.MemberAccountService
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@ExtendWith(OutputCaptureExtension::class)
class LlmUsageGuardTest {
    private val repository = FakeLlmUsageRepository()
    private val settings = LlmUsageSettings(
        item = LlmDailyLimit(memberDailyTokenLimit = 1_000, globalDailyTokenLimit = 3_000),
        chat = LlmDailyLimit(memberDailyTokenLimit = 100, globalDailyTokenLimit = 300),
    )

    // 한국 시간 2026-11-21 12:00. 오늘의 시작은 한국 시간 자정 = 2026-11-20T15:00Z.
    private val guard =
        LlmUsageGuard(
            repository,
            MemberAccountService(FakeMemberRepository()),
            settings,
            Clock.fixed(NOW, ZoneOffset.UTC),
        )

    @Test
    fun `사용자별 상한 미만이면 통과한다`() {
        record(memberId = 1, tokens = 999)

        guard.check(1, LlmUsageKind.ITEM)
    }

    @Test
    fun `사용자별 상한에 이르면 상한 초과로 거절한다`() {
        record(memberId = 1, tokens = 1_000)

        val e = assertFailsWith<AppException> { guard.check(1, LlmUsageKind.ITEM) }

        assertEquals(LlmError.LLM_LIMIT_EXCEEDED, e.errorCode)
        assertEquals("scope=MEMBER, kind=ITEM, memberId=1", e.detail)
    }

    @Test
    fun `다른 사용자의 사용량은 사용자별 상한에 섞이지 않는다`() {
        record(memberId = 2, tokens = 1_000)

        guard.check(1, LlmUsageKind.ITEM)
    }

    @Test
    fun `전체 상한에 이르면 처음 쓰는 사용자도 상한 초과로 거절한다`() {
        record(memberId = 2, tokens = 999)
        record(memberId = 3, tokens = 999)
        record(memberId = 4, tokens = 1_002)

        val e = assertFailsWith<AppException> { guard.check(1, LlmUsageKind.ITEM) }

        assertEquals(LlmError.LLM_LIMIT_EXCEEDED, e.errorCode)
        assertEquals("scope=GLOBAL, kind=ITEM", e.detail)
    }

    // 경보 llm-global-limit 가 이 문구를 조회한다(user-features.yaml). 문구를 바꾸면 경보도 고친다.
    @Test
    fun `전체 상한에 걸리면 사용자별 상한과 구분되는 로그를 남긴다`(output: CapturedOutput) {
        record(memberId = 2, tokens = 3_000)

        assertFailsWith<AppException> { guard.check(1, LlmUsageKind.ITEM) }

        val warn = output.out.lines().single { "하루 전체 토큰 상한" in it }
        assertTrue(" WARN " in warn, warn)
        assertTrue(warn.endsWith("하루 전체 토큰 상한에 걸렸다: kind=ITEM, used=3000, limit=3000"), warn)
    }

    @Test
    fun `사용자별 상한에 걸리면 전체 상한 로그를 남기지 않는다`(output: CapturedOutput) {
        record(memberId = 1, tokens = 1_000)

        assertFailsWith<AppException> { guard.check(1, LlmUsageKind.ITEM) }

        assertFalse(output.out.contains("하루 전체 토큰 상한"))
    }

    @Test
    fun `전체 상한 미만이면 통과한다`() {
        record(memberId = 2, tokens = 999)
        record(memberId = 3, tokens = 999)
        record(memberId = 4, tokens = 1_001)

        guard.check(1, LlmUsageKind.ITEM)
    }

    @Test
    fun `한국 시간 자정 전의 사용량은 오늘 상한에 넣지 않는다`() {
        record(memberId = 1, tokens = 1_000, at = Instant.parse("2026-11-20T14:59:59Z"))

        guard.check(1, LlmUsageKind.ITEM)
    }

    @Test
    fun `한국 시간 자정부터의 사용량은 오늘 상한에 넣는다`() {
        record(memberId = 1, tokens = 1_000, at = Instant.parse("2026-11-20T15:00:00Z"))

        assertFailsWith<AppException> { guard.check(1, LlmUsageKind.ITEM) }
    }

    @Test
    fun `저장물 사용량이 사용자별 · 전체 상한에 닿아도 채팅은 통과한다`() {
        record(memberId = 1, tokens = 3_000)

        assertFailsWith<AppException> { guard.check(1, LlmUsageKind.ITEM) }
        guard.check(1, LlmUsageKind.CHAT)
    }

    @Test
    fun `채팅 사용량이 사용자별 · 전체 상한에 닿아도 저장물은 통과한다`() {
        record(memberId = 1, tokens = 1_000, chatMessageId = 9)

        assertFailsWith<AppException> { guard.check(1, LlmUsageKind.CHAT) }
        guard.check(1, LlmUsageKind.ITEM)
    }

    @Test
    fun `채팅은 채팅의 상한으로 거절한다`() {
        record(memberId = 1, tokens = 100, chatMessageId = 9)

        val e = assertFailsWith<AppException> { guard.check(1, LlmUsageKind.CHAT) }

        assertEquals("scope=MEMBER, kind=CHAT, memberId=1", e.detail)
    }

    private fun record(memberId: Long, tokens: Int, at: Instant = NOW, chatMessageId: Long? = null) {
        repository.save(LlmUsage(null, memberId, LlmPurpose.ANALYZE, "model", tokens, 0, null, chatMessageId, at))
    }

    companion object {
        val NOW: Instant = Instant.parse("2026-11-21T03:00:00Z")
    }
}
