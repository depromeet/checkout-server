package com.depromeet.checkout.core.common.error

import org.junit.jupiter.api.Test
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame

class ExceptionLogsTest {
    @Test
    fun `cause 값은 AppException 이면 에러 코드 이름이고 아니면 클래스 simpleName 이다`() {
        assertEquals("INVALID_INPUT", causeName(AppException(CommonError.INVALID_INPUT, "detail")))
        assertEquals("IllegalStateException", causeName(IllegalStateException("message-marker")))
    }

    @Test
    fun `직접 만들지 않은 예외는 메시지를 클래스 이름으로 바꾸고 프레임은 그대로 둔다`() {
        val original = IllegalStateException("message-marker")

        val copy = original.withoutForeignMessages()

        assertIs<MessageRemovedException>(copy)
        assertEquals("java.lang.IllegalStateException", copy.message)
        assertEquals(original.stackTrace.toList(), copy.stackTrace.toList())
    }

    @Test
    fun `원인 사슬과 suppressed 예외의 메시지도 지운다`() {
        val original = IllegalStateException("top-marker", IOException("cause-marker"))
        original.addSuppressed(IllegalArgumentException("suppressed-marker"))

        val copy = original.withoutForeignMessages()

        assertEquals("java.io.IOException", copy.cause?.message)
        assertEquals("java.lang.IllegalArgumentException", copy.suppressed.single().message)
    }

    @Test
    fun `AppException 은 상세를 남기고 직접 만들지 않은 원인만 바꾼다`() {
        val original = AppException(CommonError.INTERNAL_ERROR, "jobId=1", IOException("cause-marker"))

        val copy = original.withoutForeignMessages()

        assertIs<AppException>(copy)
        assertEquals(CommonError.INTERNAL_ERROR, copy.errorCode)
        assertEquals("jobId=1", copy.detail)
        assertEquals("java.io.IOException", copy.cause?.message)
        assertEquals(original.stackTrace.toList(), copy.stackTrace.toList())
    }

    @Test
    fun `AppException 의 suppressed 예외 메시지도 지운다`() {
        val original = AppException(CommonError.INTERNAL_ERROR, "jobId=1")
        original.addSuppressed(IllegalStateException("suppressed-marker"))

        val copy = original.withoutForeignMessages()

        assertEquals("java.lang.IllegalStateException", copy.suppressed.single().message)
    }

    @Test
    fun `바꿀 것이 없는 AppException 은 원본을 그대로 돌려준다`() {
        val original = AppException(CommonError.INTERNAL_ERROR, "jobId=1")

        assertSame(original, original.withoutForeignMessages())
    }

    @Test
    fun `원인이 서로를 가리켜도 끝나고 되돌아오는 고리는 싣지 않는다`() {
        val first = IllegalStateException("first-marker")
        val second = IllegalArgumentException("second-marker", first)
        first.initCause(second)

        val copy = first.withoutForeignMessages()

        assertEquals("java.lang.IllegalArgumentException", copy.cause?.message)
        assertNull(copy.cause?.cause)
    }
}
