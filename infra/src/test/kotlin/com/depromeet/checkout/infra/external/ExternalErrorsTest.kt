package com.depromeet.checkout.infra.external

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.common.error.ErrorCategory
import com.depromeet.checkout.core.link.LinkError
import com.depromeet.checkout.core.llm.LlmError
import com.depromeet.checkout.core.member.AuthError
import org.junit.jupiter.api.Test
import org.springframework.http.HttpStatus
import org.springframework.web.client.HttpClientErrorException
import org.springframework.web.client.ResourceAccessException
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class ExternalErrorsTest {
    private val errors = ExternalErrors(LlmError.LLM_RATE_LIMITED, LlmError.LLM_UNAVAILABLE, service = "외부")

    @Test
    fun `429 만 호출 한도 초과이고 그 밖의 상태는 연동 실패다`() {
        assertEquals(LlmError.LLM_RATE_LIMITED, errors.codeOf(429))
        listOf(304, 400, 401, 404, 500, 503).forEach {
            assertEquals(LlmError.LLM_UNAVAILABLE, errors.codeOf(it), "$it")
        }
    }

    @Test
    fun `상세는 서비스 이름과 실패 종류를 적은 문장 뒤에 이유를 담는다`() {
        assertEquals("외부 호출 한도를 넘었다: status=429", errors.ofStatus(429, "status=429").detail)
        assertEquals("외부 호출이 실패했다: status=500", errors.ofStatus(500, "status=500").detail)
        assertEquals("외부 호출이 실패했다: cause=IOException", errors.unavailable("cause=IOException").detail)
    }

    @Test
    fun `서비스 이름이 없으면 상세에 이유만 담는다`() {
        val withoutService = ExternalErrors(LlmError.LLM_RATE_LIMITED, LlmError.LLM_UNAVAILABLE)

        assertEquals("status=500", withoutService.ofStatus(500, "status=500").detail)
    }

    @Test
    fun `응답을 받은 오류와 받지 못한 오류를 나눠 바꾸고 원인 예외를 붙이지 않는다`() {
        val response = assertFailsWith<AppException> { call { throw HttpClientErrorException(HttpStatus.NOT_FOUND) } }
        val noResponse = assertFailsWith<AppException> { call { throw ResourceAccessException("주소", IOException()) } }

        assertEquals("외부 호출이 실패했다: status=404", response.detail)
        assertEquals("외부 호출이 실패했다: cause=ResourceAccessException", noResponse.detail)
        assertNull(response.cause)
        assertNull(noResponse.cause)
    }

    @Test
    fun `이미 바꾼 예외는 그대로 나간다`() {
        val converted = AppException(LlmError.LLM_LIMIT_EXCEEDED, "이미 바꿈")

        val thrown = assertFailsWith<AppException> { call { throw converted } }

        assertEquals(converted, thrown)
    }

    @Test
    fun `성공한 값은 그대로 돌려준다`() {
        assertEquals("값", call { "값" })
    }

    @Test
    fun `호출 한도 초과와 연동 실패의 분류는 연동마다 같다`() {
        listOf(AuthError.AUTH_OAUTH_RATE_LIMITED, LlmError.LLM_RATE_LIMITED, LinkError.LINK_RATE_LIMITED).forEach {
            assertEquals(ErrorCategory.UPSTREAM_RATE_LIMITED, it.category, it.name)
        }
        listOf(AuthError.AUTH_OAUTH_UNAVAILABLE, LlmError.LLM_UNAVAILABLE, LinkError.LINK_UNAVAILABLE).forEach {
            assertEquals(ErrorCategory.SERVICE_UNAVAILABLE, it.category, it.name)
        }
    }

    private fun <T> call(block: () -> T): T = errors.call(
        onResponse = { errors.ofStatus(it.statusCode.value(), "status=${it.statusCode.value()}") },
        onNoResponse = { errors.unavailable("cause=${it.javaClass.simpleName}") },
        block = block,
    )
}
