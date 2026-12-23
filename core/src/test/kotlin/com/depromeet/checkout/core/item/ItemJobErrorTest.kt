package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.job.JobErrorCode
import com.depromeet.checkout.core.job.JobFailure
import com.depromeet.checkout.core.link.LinkError
import com.depromeet.checkout.core.llm.LlmError
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.test.assertEquals
import kotlin.test.assertSame

class ItemJobErrorTest {
    @Test
    fun `저장물이 정하는 실패는 저장물이 바뀌었을 때만 다시 시도한다`() {
        assertEquals(setOf("ITEM_VERSION_CONFLICT"), ItemJobError.entries.retryableNames())
    }

    @Test
    fun `LLM 오류는 사용량 상한만 다시 시도하지 않는다`() {
        val errors = LlmError.entries.map { it.asJobError() }

        assertEquals(setOf("LLM_RATE_LIMITED", "LLM_UNAVAILABLE"), errors.retryableNames())
    }

    @Test
    fun `링크 수집 오류는 없는 글과 접근 거절을 다시 시도하지 않는다`() {
        val errors = LinkError.entries.map { it.asJobError() }

        assertEquals(setOf("LINK_RATE_LIMITED", "LINK_UNAVAILABLE"), errors.retryableNames())
    }

    @Test
    fun `외부 오류의 실패 코드는 오류 이름 그대로다`() {
        val codes = LlmError.entries.map { it.asJobError().name } + LinkError.entries.map { it.asJobError().name }

        assertEquals(LlmError.entries.map { it.name } + LinkError.entries.map { it.name }, codes)
    }

    @Test
    fun `LLM 오류를 작업 실패로 바꿔도 원래 예외가 원인으로 남는다`() {
        val error = AppException(LlmError.LLM_UNAVAILABLE)

        val failure = assertThrows<JobFailure> { llmErrorAsJobFailure { throw error } }

        assertSame(error, failure.cause)
    }

    @Test
    fun `링크 수집 오류를 작업 실패로 바꿔도 원래 예외가 원인으로 남는다`() {
        val error = AppException(LinkError.LINK_UNAVAILABLE)

        val failure = assertThrows<JobFailure> { linkErrorAsJobFailure { throw error } }

        assertSame(error, failure.cause)
    }

    private fun List<JobErrorCode>.retryableNames() = filter { it.retryable }.map { it.name }.toSet()
}
