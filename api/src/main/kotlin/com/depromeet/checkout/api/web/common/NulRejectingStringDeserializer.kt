package com.depromeet.checkout.api.web.common

import org.springframework.boot.jackson.JacksonComponent
import tools.jackson.core.JsonParser
import tools.jackson.databind.DeserializationContext
import tools.jackson.databind.deser.jdk.StringDeserializer
import tools.jackson.databind.exc.MismatchedInputException

/**
 * 요청 본문(JSON)의 문자열 값에 NUL 문자(U+0000)가 있으면 거절하는 한 곳. PostgreSQL 은 NUL 이 든 문자열을 저장하지 못해,
 * 막지 않으면 저장할 때 DB 예외가 나 500 이 된다. 도메인 규칙이 아니라 저장소가 받지 못하는 문자라 모델마다 검사하지 않고 여기서 막는다.
 *
 * 앱의 JSON 설정(Spring Boot 가 만드는 `JsonMapper`)에 String 역직렬화기로 등록돼, 요청 DTO 의 모든 문자열 자리(필드, 목록 원소, 안쪽 객체)에
 * 걸린다. 새 DTO 에 따로 붙일 것은 없다. 읽는 방식은 Jackson 기본 [StringDeserializer] 그대로이고, 읽은 값만 검사한다.
 * 거절은 [NulCharacterException] 이고, Spring 이 `HttpMessageNotReadableException` 으로 감싸 [GlobalExceptionHandler] 가
 * 400 `INVALID_INPUT` 으로 응답한다. 로그는 [ApiFailureLog] 가 `fields=memo:NulCharacter`처럼 필드 이름과 규칙만 남긴다.
 *
 * 쿼리 파라미터 · 경로 변수는 거치지 않는다. 지금은 그 문자열이 DB 에 그대로 닿는 API 가 없다(enum 변환 · 커서 디코딩 · 숫자 변환).
 */
@JacksonComponent
class NulRejectingStringDeserializer : StringDeserializer() {
    override fun deserialize(p: JsonParser, ctxt: DeserializationContext): String? {
        val value = super.deserialize(p, ctxt)
        if (value != null && value.contains(NUL)) throw NulCharacterException(p)
        return value
    }

    private companion object {
        const val NUL = '\u0000'
    }
}

/**
 * 요청 본문 문자열에 NUL 문자가 있다. 이름(`NulCharacter`)이 API 실패 로그 `fields`의 규칙이 된다. 메시지에 값을 넣지 않는다.
 */
class NulCharacterException(p: JsonParser) :
    MismatchedInputException(p, "문자열에 NUL 문자(U+0000)가 있다", String::class.java)
