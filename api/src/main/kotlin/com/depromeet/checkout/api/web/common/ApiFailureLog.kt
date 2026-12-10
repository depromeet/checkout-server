package com.depromeet.checkout.api.web.common

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.common.error.ErrorCode
import jakarta.servlet.http.HttpServletRequest
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken

/**
 * API 실패 로그 한 줄의 문구와 값. [GlobalExceptionHandler] · [AuthenticationErrorEntryPoint] 가 같은 형식으로 남긴다.
 *
 * `[<에러 코드>] API 요청이 실패했다: method=…, path=…, memberId=…, detail=…` 모양이다. 머리말은 로그 대시보드가 도메인을 가르는 데 쓴다.
 * 경로는 쿼리 문자열을 뺀 `requestURI`다. 회원 번호는 액세스 토큰으로 인증된 요청에만 붙는다.
 * [AppException] 은 상세(`detail`)를, 직접 만들지 않은 예외는 메시지 대신 종류(`cause`)만 남긴다. 그 메시지에 요청 값이 섞일 수 있어서다.
 */
internal class ApiFailureLog(errorCode: ErrorCode, request: HttpServletRequest, e: Exception) {
    val format: String
    val arguments: Array<Any?>

    init {
        val keys = mutableListOf("method", "path")
        val values = mutableListOf<Any?>(errorCode.name, request.method, request.requestURI)
        currentMemberId()?.let {
            keys += "memberId"
            values += it
        }
        if (e is AppException) {
            if (e.detail != null) {
                keys += "detail"
                values += e.detail
            }
        } else {
            keys += "cause"
            values += e.javaClass.simpleName
        }
        format = "[{}] API 요청이 실패했다: " + keys.joinToString(", ") { it + "={}" }
        arguments = values.toTypedArray()
    }

    private fun currentMemberId(): Long? =
        (SecurityContextHolder.getContext().authentication as? JwtAuthenticationToken)?.token?.subject?.toLongOrNull()
}

/**
 * 메시지를 뺀 스택. 직접 만들지 않은 예외(DB · HTTP 클라이언트 · 라이브러리)는 메시지에 요청 값이나 주소가 섞일 수 있어,
 * 예외 종류와 프레임만 남긴 사본으로 바꿔 로그에 붙인다. [AppException] 은 메시지가 상세라 그대로 두고 원인만 바꾼다.
 */
internal fun Throwable.withoutForeignMessages(depth: Int = 0): Throwable {
    val cause = cause?.takeIf { it !== this && depth < MAX_CAUSE_DEPTH }?.withoutForeignMessages(depth + 1)
    val copy = if (this is AppException) {
        if (cause === this.cause) return this
        AppException(errorCode, detail, cause)
    } else {
        MessageRemovedException(javaClass.name, cause)
    }
    copy.stackTrace = stackTrace
    return copy
}

/** 메시지를 지운 예외의 자리. 문구에는 원래 예외의 클래스 이름만 둔다. */
internal class MessageRemovedException(originalClassName: String, cause: Throwable?) :
    RuntimeException(originalClassName, cause, false, true)

private const val MAX_CAUSE_DEPTH = 16
