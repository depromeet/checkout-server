package com.depromeet.checkout.api.web.common

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.common.error.ErrorCode
import com.depromeet.checkout.core.common.error.causeName
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.validation.BindException
import org.springframework.web.bind.MissingServletRequestParameterException
import org.springframework.web.method.annotation.HandlerMethodValidationException
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException
import tools.jackson.core.JacksonException

/**
 * API 실패 로그 한 줄의 문구와 값. [GlobalExceptionHandler] · [AuthenticationErrorEntryPoint] 가 같은 형식으로 남긴다.
 *
 * `[<에러 코드>] API 요청이 실패했다: method=…, path=…, memberId=…, detail=… | cause=…, fields=…` 모양이다.
 * 머리말은 로그 대시보드가 도메인을 가르는 데 쓴다.
 * 경로는 쿼리 문자열을 뺀 `requestURI`다. 회원 번호는 액세스 토큰으로 인증된 요청에만 붙는다.
 * [AppException] 은 상세(`detail`)를, 직접 만들지 않은 예외는 메시지 대신 종류(`cause`)만 남긴다. 그 메시지에 요청 값이 섞일 수 있어서다.
 * 요청 검증 실패면 틀린 필드 · 파라미터 이름과 어긴 규칙(`fields`, `title:NotBlank`)을 붙인다. 값과 메시지는 남기지 않는다.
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
            values += causeName(e)
            invalidFields(e).takeIf { it.isNotEmpty() }?.let {
                keys += "fields"
                values += it.joinToString(",")
            }
        }
        format = "[{}] API 요청이 실패했다: " + keys.joinToString(", ") { it + "={}" }
        arguments = values.toTypedArray()
    }

    private fun currentMemberId(): Long? =
        (SecurityContextHolder.getContext().authentication as? JwtAuthenticationToken)?.token?.subject?.toLongOrNull()

    /**
     * 요청 검증에서 틀린 필드 · 파라미터를 `이름:규칙`으로 적은 것. 본문 필드는 점으로 이은 경로(`items.url`)다.
     * 규칙은 어긴 검증 규칙의 이름이다: 검증 오류 코드(`NotBlank`, `Size`, `typeMismatch`), 빠진 파라미터는 `missing`,
     * 본문을 읽다 실패하면 찾은 Jackson 예외의 이름에서 `Exception`을 뗀 것(`InvalidFormat`). 거절된 값과 메시지는 남기지 않는다.
     * 본문을 읽다 실패한 경우 이름이 요청이 보낸 키일 수 있어, 이름 모양([FIELD_NAME])인 것만 최대 [MAX_FIELDS] 개 남긴다.
     * 규칙이 모양([RULE_NAME])이 아니거나 없으면 이름만 남긴다.
     */
    private fun invalidFields(e: Exception): List<String> {
        val fields: List<Pair<String, String?>> = when (e) {
            is BindException ->
                e.fieldErrors.map { it.field to it.code } + e.globalErrors.map { it.objectName to it.code }
            is MissingServletRequestParameterException -> listOf(e.parameterName to "missing")
            is MethodArgumentTypeMismatchException -> listOf(e.name to "typeMismatch")
            is HandlerMethodValidationException -> e.parameterValidationResults.mapNotNull { result ->
                result.methodParameter.parameterName?.let {
                    it to
                        result.resolvableErrors.firstOrNull()?.codes?.lastOrNull()
                }
            }
            // 요청 본문을 읽다 난 실패만 본다. 응답 직렬화 · 내부 JSON 실패의 경로는 요청 필드가 아니다.
            is HttpMessageNotReadableException -> generateSequence<Throwable>(e) { it.cause }.take(MAX_CAUSE_DEPTH)
                .filterIsInstance<JacksonException>()
                .firstOrNull()
                ?.let { jackson ->
                    jackson.path.mapNotNull { it.propertyName }.takeIf { it.isNotEmpty() }
                        ?.let { listOf(it.joinToString(".") to jackson.javaClass.simpleName.removeSuffix("Exception")) }
                }
                .orEmpty()
            else -> emptyList()
        }
        return fields.filter { (name, _) -> FIELD_NAME.matches(name) }
            .map { (name, rule) -> if (rule != null && RULE_NAME.matches(rule)) "$name:$rule" else name }
            .distinct()
            .take(MAX_FIELDS)
    }

    private companion object {
        val FIELD_NAME = Regex("[A-Za-z0-9_.\\[\\]]{1,64}")
        val RULE_NAME = Regex("[A-Za-z0-9_]{1,64}")
        const val MAX_FIELDS = 10
        const val MAX_CAUSE_DEPTH = 16
    }
}
