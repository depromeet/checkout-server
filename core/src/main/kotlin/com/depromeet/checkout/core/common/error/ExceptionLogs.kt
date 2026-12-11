package com.depromeet.checkout.core.common.error

import java.util.Collections
import java.util.IdentityHashMap

/**
 * 로그의 `cause=` 값. [AppException] 이면 에러 코드 이름, 아니면 예외 클래스의 `simpleName` 이다.
 * 예외 메시지는 남기지 않는다(`.claude/rules/logging.md` "남기면 안 되는 것").
 */
fun causeName(e: Throwable): String = (e as? AppException)?.errorCode?.name ?: e.javaClass.simpleName

/**
 * 스택을 로그에 붙일 때 넘기는 사본. 직접 만들지 않은 예외(DB · HTTP 클라이언트 · 라이브러리)는 메시지에 값 · 주소 · 사용자 데이터가
 * 섞일 수 있어, 예외 종류와 프레임만 남긴 [MessageRemovedException] 으로 바꾼다. 원인(cause)과 suppressed 예외도 같은 방식으로 바꾼다.
 * [AppException] 은 메시지가 상세(detail)라 남길 수 있어 그대로 두고 원인 · suppressed 만 바꾼다. 바꿀 것이 없으면 원본을 돌려준다.
 * 원인 사슬이 자기를 다시 가리키면 그 고리는 싣지 않는다.
 */
fun Throwable.withoutForeignMessages(): Throwable =
    copyWithoutForeignMessages(this, Collections.newSetFromMap(IdentityHashMap()))

private fun copyWithoutForeignMessages(e: Throwable, seen: MutableSet<Throwable>): Throwable {
    seen += e
    val cause = e.cause?.takeIf { it !in seen }?.let { copyWithoutForeignMessages(it, seen) }
    val suppressed = e.suppressed.filter { it !in seen }.map { copyWithoutForeignMessages(it, seen) }
    val copy = if (e is AppException) {
        if (cause === e.cause &&
            suppressed.size == e.suppressed.size &&
            suppressed.indices.all { suppressed[it] === e.suppressed[it] }
        ) {
            return e
        }
        AppException(e.errorCode, e.detail, cause)
    } else {
        MessageRemovedException(e.javaClass.name, cause)
    }
    copy.stackTrace = e.stackTrace
    suppressed.forEach(copy::addSuppressed)
    return copy
}

/**
 * 메시지를 지운 예외의 자리. 메시지에는 원래 예외의 클래스 이름만 둔다. [withoutForeignMessages] 로만 만든다.
 * 로그 대시보드는 예외 종류가 이 이름이면 메시지(원래 클래스 이름)를 예외 종류로 보인다.
 */
class MessageRemovedException internal constructor(originalClassName: String, cause: Throwable?) :
    RuntimeException(originalClassName, cause)
