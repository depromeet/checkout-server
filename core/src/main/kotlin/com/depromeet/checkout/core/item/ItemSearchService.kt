package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.llm.EmbeddingRequest
import com.depromeet.checkout.core.llm.EmbeddingTask
import com.depromeet.checkout.core.llm.LlmService
import org.springframework.stereotype.Service

/** 채팅 검색. 채팅 답변이 부른다. [ItemService] 와 나눈 이유는 docs/architecture.md 10장에 있다. */
@Service
class ItemSearchService(
    private val savedItemRepository: SavedItemRepository,
    private val llmService: LlmService,
    private val settings: ItemSearchSettings,
) {
    /**
     * 질문 벡터를 만들어(외부 호출, 트랜잭션 없음) [memberId] 의 지우지 않은 저장물 중 기준값을 넘는 것을
     * 관련도순으로 [limit] 개까지 돌려준다. 질문 벡터의 사용량은 [chatMessageId] 로 기록한다.
     * 외부 AI 전송 동의 확인은 부르는 쪽(채팅 답변)이 한다.
     */
    fun searchRelated(memberId: Long, question: String, chatMessageId: Long, limit: Int): List<ItemSearchHit> {
        val query = llmService.embed(
            memberId = memberId,
            request = EmbeddingRequest(EmbeddingTask.QUERY, question),
            chatMessageId = chatMessageId,
        ).vector
        return savedItemRepository.findEmbeddings(memberId)
            .mapNotNull { embedding ->
                cosineSimilarity(query, embedding.vector)
                    ?.takeIf { it > settings.minSimilarity }
                    ?.let { embedding.savedItemId to it }
            }
            .sortedByDescending { it.second }
            .take(limit)
            .mapNotNull { (itemId, similarity) ->
                // 벡터를 읽은 뒤 지워졌을 수 있어 다시 거른다.
                savedItemRepository.findMine(memberId, itemId)
                    ?.let {
                        ItemSearchHit(it, savedItemRepository.findKeywords(itemId).map { k -> k.keyword }, similarity)
                    }
            }
    }
}
