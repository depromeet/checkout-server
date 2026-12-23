package com.depromeet.checkout.infra.external

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.common.error.ErrorCode
import org.springframework.http.HttpStatus
import org.springframework.web.client.RestClientException
import org.springframework.web.client.RestClientResponseException

/**
 * 외부 연동 오류를 내부 예외로 바꾸는 공통 매핑. 연동마다 하나씩 만들어 쓴다.
 * 응답 오류 429 는 호출 한도 초과([rateLimited]), 그 밖의 응답 오류 · 응답 시간 초과 · 연결 실패는 연동 실패([unavailable])다.
 *
 * 연동마다 다른 규칙(카카오 인가 코드 오류, Claude 크레딧 소진, 없는 링크 등)은 이 매핑보다 먼저 각 클라이언트가 [call] 에 넘기는 함수에서 가른다.
 * 로그는 남기지 않는다. 경보 · 대시보드가 찾는 Claude · Gemini 의 로그 문구를 각 클라이언트에서 그대로 검색할 수 있게 하기 위해서다.
 *
 * [service] 가 있으면 예외 상세를 "<서비스> 호출이 실패했다: <이유>" 문장으로, 없으면(링크 수집) 이유만 담는다.
 * 카카오의 상세 문장은 외부 API 실패 대시보드가 찾는다(logging.md). 문장을 바꾸면 대시보드도 고친다.
 */
internal class ExternalErrors(
    private val rateLimited: ErrorCode,
    private val unavailable: ErrorCode,
    private val service: String? = null,
) {
    /**
     * [block] 의 외부 오류를 바꿔 던진다. 응답을 받은 오류는 [onResponse], 받지 못한 오류(응답 시간 초과 · 연결 실패 등)는 [onNoResponse] 가 만든 예외다.
     * [onResponse] 는 그 연동에만 있는 규칙을 먼저 가르고 나머지를 [ofStatus] 로 돌린다. [unavailable] 로 돌리면 429 가 구분되지 않는다.
     * 만든 예외에 원인 예외를 붙이지 않는다. 원인의 메시지에 응답 본문이나 요청 주소가 들어 있어 에러 로그에 그대로 찍히기 때문이다.
     */
    fun <T> call(
        onResponse: (RestClientResponseException) -> RuntimeException,
        onNoResponse: (RestClientException) -> RuntimeException,
        block: () -> T,
    ): T = try {
        block()
    } catch (e: RestClientResponseException) {
        throw onResponse(e)
    } catch (e: RestClientException) {
        throw onNoResponse(e)
    }

    /** 오류 응답의 상태 코드에 맞는 에러 코드. */
    fun codeOf(status: Int): ErrorCode =
        if (status == HttpStatus.TOO_MANY_REQUESTS.value()) rateLimited else unavailable

    /** 오류 응답을 바꾼 예외. [reason] 은 로그 규칙의 `key=value` 다. 응답 본문을 넣지 않는다. */
    fun ofStatus(status: Int, reason: String): AppException {
        val code = codeOf(status)
        return exception(code, if (code == rateLimited) "호출 한도를 넘었다" else "호출이 실패했다", reason)
    }

    /** 상태 코드로 가르지 않는 연동 실패(응답 시간 초과, 연결 실패, 쓸 값이 없는 응답 등). */
    fun unavailable(reason: String): AppException = exception(unavailable, "호출이 실패했다", reason)

    private fun exception(code: ErrorCode, sentence: String, reason: String) =
        AppException(code, if (service == null) reason else "$service $sentence: $reason")
}
