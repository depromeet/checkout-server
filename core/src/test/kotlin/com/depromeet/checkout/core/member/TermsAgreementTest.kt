package com.depromeet.checkout.core.member

import org.junit.jupiter.api.Test
import java.time.Instant
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 한 약관의 이력으로 어떤 버전에 동의한 상태인지 판정한다. 지금 버전을 올린 뒤의 판정도 여기서 버전을 직접 넣어 확인한다. */
class TermsAgreementTest {
    @Test
    fun `그 버전에 동의했으면 동의한 상태다`() {
        assertTrue(listOf(agreed(2)).isAgreedTo(2))
    }

    @Test
    fun `기록이 없으면 동의하지 않은 상태다`() {
        assertFalse(emptyList<TermsAgreement>().isAgreedTo(1))
    }

    @Test
    fun `옛 버전에만 동의했으면 동의하지 않은 상태다`() {
        assertFalse(listOf(agreed(1)).isAgreedTo(2))
    }

    @Test
    fun `더 높은 버전에 동의했으면 동의한 상태다`() {
        assertTrue(listOf(agreed(2)).isAgreedTo(1))
    }

    @Test
    fun `버전의 크기는 숫자로 비교한다`() {
        assertTrue(listOf(agreed(10)).isAgreedTo(9))
        assertFalse(listOf(agreed(9)).isAgreedTo(10))
    }

    @Test
    fun `높은 버전에 동의한 뒤 철회했으면 철회 기록의 버전이 낮아도 동의하지 않은 상태다`() {
        val records = listOf(agreed(2), withdrawn(1))

        assertFalse(records.isAgreedTo(1))
        assertFalse(records.isAgreedTo(2))
    }

    @Test
    fun `철회한 뒤 다시 동의했으면 동의한 버전까지만 동의한 상태다`() {
        val records = listOf(agreed(2), withdrawn(1), agreed(1))

        assertTrue(records.isAgreedTo(1))
        assertFalse(records.isAgreedTo(2))
    }

    @Test
    fun `높은 버전에 동의한 뒤 옛 버전의 동의가 늦게 붙어도 높은 버전에 동의한 상태다`() {
        assertTrue(listOf(agreed(2), agreed(1)).isAgreedTo(2))
    }

    @Test
    fun `버전이 음수인 기록은 만들 수 없다`() {
        assertFailsWith<IllegalArgumentException> { agreed(-1) }
    }

    private fun agreed(version: Int) = TermsAgreement(TermsType.AI_TRANSFER, version, TermsAction.AGREED, NOW)

    private fun withdrawn(version: Int) = TermsAgreement(TermsType.AI_TRANSFER, version, TermsAction.WITHDRAWN, NOW)

    companion object {
        private val NOW = Instant.parse("2026-12-28T03:00:00Z")
    }
}
