package com.depromeet.checkout.core.llm

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.member.MemberAccountService
import org.springframework.stereotype.Service
import java.time.Clock

/**
 * LLM · 임베딩 호출의 입구. 상한 검사 → 호출 → 사용량 기록 순서로 한다.
 *
 * 외부 호출을 하므로 `@Transactional` 을 붙이지 않는다. 사용량은 [LlmUsageRepository.save] 가 스스로 커밋해,
 * 부른 쪽의 저장이 실패해도 쓴 토큰이 남는다.
 */
@Service
class LlmService(
    private val llmClient: LlmClient,
    private val embeddingClient: EmbeddingClient,
    private val usageRepository: LlmUsageRepository,
    memberAccountService: MemberAccountService,
    settings: LlmUsageSettings,
    private val clock: Clock,
) {
    private val usageGuard = LlmUsageGuard(usageRepository, memberAccountService, settings, clock)

    /**
     * 상한에 걸리면 호출하지 않고 [LlmError.LLM_LIMIT_EXCEEDED] 를 던진다. 호출 실패는 [LlmClient] 가 던진 예외가 그대로 나가고
     * 사용량은 기록하지 않는다. 응답에 텍스트가 없으면 쓴 토큰은 기록하고 [LlmError.LLM_UNAVAILABLE] 을 던진다.
     *
     * @param processingJobId 분석·임베딩 호출이면 처리 작업 ID
     * @param chatMessageId 채팅 호출(질문 벡터 포함)이면 답변 메시지 ID
     */
    fun generate(
        memberId: Long,
        purpose: LlmPurpose,
        request: LlmRequest,
        processingJobId: Long? = null,
        chatMessageId: Long? = null,
    ): LlmResponse {
        usageGuard.check(memberId, LlmUsageKind.of(chatMessageId))
        val response = llmClient.generate(request)
        usageRepository.save(
            LlmUsage(
                id = null,
                memberId = memberId,
                purpose = purpose,
                model = response.model,
                inputTokens = response.inputTokens,
                outputTokens = response.outputTokens,
                processingJobId = processingJobId,
                chatMessageId = chatMessageId,
                createdAt = clock.instant(),
            ),
        )
        if (response.text.isBlank()) {
            throw AppException(LlmError.LLM_UNAVAILABLE, "LLM 응답이 비어 있다: model=${response.model}")
        }
        return response
    }

    /**
     * 임베딩. [generate] 와 같은 상한 검사와 사용량 기록(EMBED, 출력 토큰 0)을 한다. 응답에 토큰 수가 없으면 0 으로 기록한다.
     *
     * @param processingJobId 저장물 벡터면 처리 작업 ID
     * @param chatMessageId 질문 벡터면 답변 메시지 ID
     */
    fun embed(
        memberId: Long,
        request: EmbeddingRequest,
        processingJobId: Long? = null,
        chatMessageId: Long? = null,
    ): EmbeddingResponse {
        usageGuard.check(memberId, LlmUsageKind.of(chatMessageId))
        val response = embeddingClient.embed(request)
        usageRepository.save(
            LlmUsage(
                id = null,
                memberId = memberId,
                purpose = LlmPurpose.EMBED,
                model = response.model,
                inputTokens = response.inputTokens,
                outputTokens = 0,
                processingJobId = processingJobId,
                chatMessageId = chatMessageId,
                createdAt = clock.instant(),
            ),
        )
        return response
    }
}
