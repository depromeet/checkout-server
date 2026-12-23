package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.job.JobErrorCode
import com.depromeet.checkout.core.link.LinkError
import com.depromeet.checkout.core.llm.LlmError
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class ItemJobErrorTest {
    @Test
    fun `저장물이 정하는 실패는 저장물이 바뀌었을 때만 다시 시도한다`() {
        assertEquals(setOf("ITEM_VERSION_CONFLICT"), ItemJobError.entries.retryableNames())
    }

    @Test
    fun `LLM 오류는 이름을 그대로 쓰고 사용량 상한만 다시 시도하지 않는다`() {
        val errors = LlmError.entries.map { it.asJobError() }

        assertEquals(LlmError.entries.map { it.name }, errors.map { it.name })
        assertEquals(setOf("LLM_RATE_LIMITED", "LLM_UNAVAILABLE"), errors.retryableNames())
    }

    @Test
    fun `링크 수집 오류는 이름을 그대로 쓰고 없는 글과 접근 거절은 다시 시도하지 않는다`() {
        val errors = LinkError.entries.map { it.asJobError() }

        assertEquals(LinkError.entries.map { it.name }, errors.map { it.name })
        assertEquals(setOf("LINK_RATE_LIMITED", "LINK_UNAVAILABLE"), errors.retryableNames())
    }

    private fun List<JobErrorCode>.retryableNames() = filter { it.retryable }.map { it.name }.toSet()
}
