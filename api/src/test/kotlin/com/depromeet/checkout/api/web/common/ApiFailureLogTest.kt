package com.depromeet.checkout.api.web.common

import com.depromeet.checkout.core.common.error.CommonError
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.validation.BeanPropertyBindingResult
import org.springframework.validation.BindException
import org.springframework.validation.FieldError
import org.springframework.validation.ObjectError
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** 요청 검증 실패의 `fields` 값. MVC 가 만들기 어려운 오류 코드 모양을 직접 만든 검증 결과로 확인한다. */
class ApiFailureLogTest {
    private val request = MockHttpServletRequest("POST", "/sample")

    @Test
    fun `필드 오류는 이름과 오류 코드를, 객체 오류는 객체 이름과 오류 코드를 남긴다`() {
        val result = BeanPropertyBindingResult(Any(), "body").apply {
            addError(fieldError("title", "NotBlank"))
            addError(ObjectError("body", arrayOf("body.PeriodOrder", "PeriodOrder"), null, "value-marker"))
        }

        val arguments = ApiFailureLog(CommonError.INVALID_INPUT, request, BindException(result)).arguments

        assertEquals("title:NotBlank,body:PeriodOrder", arguments.last())
    }

    @Test
    fun `오류 코드가 규칙 이름 모양이 아니면 이름만 남긴다`() {
        val result = BeanPropertyBindingResult(Any(), "body").apply {
            addError(fieldError("title", "value-marker 값"))
            addError(fieldError("count", null))
        }

        val arguments = ApiFailureLog(CommonError.INVALID_INPUT, request, BindException(result)).arguments

        assertEquals("title,count", arguments.last())
        assertFalse(arguments.any { "value-marker" in it.toString() })
    }

    private fun fieldError(field: String, code: String?) = FieldError(
        "body",
        field,
        "value-marker",
        false,
        code?.let {
            arrayOf("$it.body.$field", it)
        },
        null,
        "value-marker",
    )
}
