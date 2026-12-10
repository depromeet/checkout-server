package com.depromeet.checkout.core.job

import com.depromeet.checkout.core.common.error.AppException
import java.util.Collections
import java.util.IdentityHashMap

/**
 * 로그의 `cause=` 값. [AppException] 이면 에러 코드 이름, 아니면 예외 클래스의 `simpleName` 이다.
 * 예외 메시지는 남기지 않는다(`.claude/rules/logging.md` "남기면 안 되는 것").
 */
fun causeName(e: Throwable): String = (e as? AppException)?.errorCode?.name ?: e.javaClass.simpleName

/**
 * 메시지를 뺀 예외. 스택을 로그에 남길 때 원래 예외 대신 넘겨 예외 클래스와 프레임만 남긴다.
 * 직접 만들지 않은 예외의 메시지에는 주소 · 사용자 데이터가 섞일 수 있어서다(`.claude/rules/logging.md` "남기면 안 되는 것").
 * 메시지 자리에는 원래 예외의 클래스 이름이 들어가고, 원인(cause)과 suppressed 예외도 같은 방식으로 바꾼다.
 */
class StackOnlyException private constructor(originalType: String) : RuntimeException(originalType) {
    companion object {
        fun of(e: Throwable): StackOnlyException = copy(e, Collections.newSetFromMap(IdentityHashMap()))

        private fun copy(e: Throwable, seen: MutableSet<Throwable>): StackOnlyException {
            seen += e
            return StackOnlyException(e.javaClass.name).also { copied ->
                copied.stackTrace = e.stackTrace
                e.cause?.takeIf { it !in seen }?.let { copied.initCause(copy(it, seen)) }
                e.suppressed.filter { it !in seen }.forEach { copied.addSuppressed(copy(it, seen)) }
            }
        }
    }
}
