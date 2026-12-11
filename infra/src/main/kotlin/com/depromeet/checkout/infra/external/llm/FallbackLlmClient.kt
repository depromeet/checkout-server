package com.depromeet.checkout.infra.external.llm

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.llm.LlmClient
import com.depromeet.checkout.core.llm.LlmError
import com.depromeet.checkout.core.llm.LlmRequest
import com.depromeet.checkout.core.llm.LlmResponse
import org.slf4j.LoggerFactory

/**
 * [primary] 의 크레딧·지출 한도가 소진되면([LlmCreditExhaustedException]) 같은 요청으로 [fallback] 을 부른다. 지금은 Claude → Gemini 다.
 *
 * 일시 오류(호출 한도 초과, 5xx, 타임아웃)는 넘기지 않고 그대로 던진다. 응답의 모델은 실제로 응답한 벤더의 것이라
 * 사용량 기록([com.depromeet.checkout.core.llm.LlmService])에 그대로 남는다.
 * 소진 예외는 infra 밖으로 내보내지 않는다. [fallback] 이 없거나(대체 벤더 키 없음) [fallback] 까지 소진되면 [LlmError.LLM_UNAVAILABLE] 로 바꾼다.
 */
class FallbackLlmClient(private val primary: LlmClient, private val fallback: LlmClient?) : LlmClient {
    override fun generate(request: LlmRequest): LlmResponse {
        try {
            return primary.generate(request)
        } catch (e: LlmCreditExhaustedException) {
            if (fallback == null) throw AppException(LlmError.LLM_UNAVAILABLE, "no fallback: ${e.message}")
            // 소진 사유(상태 코드 · 오류 종류)는 기본 벤더 클라이언트가 바로 앞 줄에 남겼다. 되풀이하지 않는다.
            log.warn("기본 LLM 크레딧 소진, 대체 LLM 으로 넘긴다")
        }
        try {
            return fallback.generate(request)
        } catch (e: LlmCreditExhaustedException) {
            throw AppException(LlmError.LLM_UNAVAILABLE, "fallback exhausted: ${e.message}")
        }
    }

    companion object {
        private val log = LoggerFactory.getLogger(FallbackLlmClient::class.java)
    }
}
