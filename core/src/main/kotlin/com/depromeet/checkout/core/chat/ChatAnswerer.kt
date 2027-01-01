package com.depromeet.checkout.core.chat

import com.depromeet.checkout.core.item.ItemSearchHit
import com.depromeet.checkout.core.link.Platform
import java.time.Instant

/**
 * 찾은 저장물만 근거로 질문에 답한다(외부 LLM 호출). 구현은 infra 의 `external/llm` 에 둔다.
 *
 * 검색 · 찾지 못함 판단 · 관련 저장물 개수 제한은 [ChatAnswerService] 가 한다. 구현은 `LlmService` 를 거쳐 사용량 상한 검사와
 * 사용량 기록(CHAT)을 하고, LLM 오류는 `LlmError` 의 `AppException` 으로 던진다. 응답 형식이 틀려도 `LLM_UNAVAILABLE` 이다.
 */
interface ChatAnswerer {
    fun answer(request: ChatAnswerRequest): ChatAnswerDraft
}

/** 질문과 후보 저장물. 앞 대화는 주지 않는다. 모두 사용자 데이터라 로그에 남기지 않는다. */
data class ChatAnswerRequest(
    val memberId: Long,
    val chatMessageId: Long,
    val question: String,
    val candidates: List<ChatCandidate>,
) {
    init {
        require(candidates.isNotEmpty()) { "후보 저장물이 없으면 답변기를 부르지 않는다" }
    }
}

/** LLM 에 주는 저장물 하나. 제목 · 요약 · 주제어 · 메모 · 플랫폼 · 저장일만 준다. */
data class ChatCandidate(
    val savedItemId: Long,
    val title: String?,
    val summary: String?,
    val keywords: List<String>,
    val memo: String?,
    val platform: Platform,
    val savedAt: Instant,
) {
    companion object {
        fun of(hit: ItemSearchHit) = ChatCandidate(
            savedItemId = hit.item.id!!,
            title = hit.item.title,
            summary = hit.item.summary,
            keywords = hit.keywords,
            memo = hit.item.memo,
            platform = hit.item.platform,
            savedAt = hit.item.createdAt,
        )
    }
}

/** 답변기가 만든 답변 글과 답변에 쓴 저장물 번호. 번호는 후보 밖의 것이 섞일 수 있어 [ChatAnswer.compose] 가 거른다. */
data class ChatAnswerDraft(val content: String, val citedItemIds: List<Long>) {
    init {
        require(content.isNotBlank()) { "답변 글은 비어 있을 수 없다" }
    }
}

/** [unsupported] 는 채팅이 답할 수 없는 종류의 질문이라 찾지 않고 정해진 문구로 답했을 때만 있다. */
data class ChatAnswer(
    val content: String,
    val sources: List<ChatAnswerSource>,
    val unsupported: ChatUnsupportedQuestion? = null,
) {
    init {
        require(content.isNotBlank()) { "답변 글은 비어 있을 수 없다" }
        require(sources.map { it.savedItemId }.toSet().size == sources.size) { "관련 저장물은 겹치지 않는다" }
        require(sources.size <= MAX_SOURCES) { "관련 저장물은 ${MAX_SOURCES}개 이하다" }
        require(unsupported == null || sources.isEmpty()) { "찾지 않고 답했으면 관련 저장물이 없다" }
    }

    /** 답변에 쓴 저장물을 먼저 두고, 같은 쪽 안에서는 받은 순서를 지킨다. */
    fun toReferences(chatMessageId: Long): List<ChatMessageReference> = sources
        .sortedByDescending { it.cited }
        .mapIndexed { index, source -> ChatMessageReference(chatMessageId, source.savedItemId, index, source.cited) }

    companion object {
        const val MAX_SOURCES = 5

        /** 관련 저장물 없음 안내. PRD 4-4 화면 상태에서 정한 문구다. */
        const val NOT_FOUND_CONTENT = "모아둔 정보에서는 찾지 못했어요. 다른 질문으로 다시 찾아볼까요?"

        /** 담은 정보의 개수 · 순서를 묻는 질문([asksCountOrOrder])에 LLM 을 부르지 않고 주는 답이다. */
        const val COUNT_ORDER_CONTENT =
            "개수를 세거나 순서대로 골라 드리는 건 아직 어려워요. 찾고 싶은 내용을 알려 주시면 찾아볼게요."

        fun countOrderUnsupported() = ChatAnswer(COUNT_ORDER_CONTENT, emptyList(), ChatUnsupportedQuestion.COUNT_ORDER)

        /** 관련 저장물 없음. 기준값을 넘는 저장물이 없어 LLM 을 부르지 않았거나, 답변에 쓴 저장물이 하나도 없을 때다. */
        fun notFound() = ChatAnswer(NOT_FOUND_CONTENT, emptyList())

        /**
         * 답변기가 쓴 번호 중 후보에 있는 것만 답변에 쓴 저장물로 본다. 쓴 것이 하나도 없으면 [notFound] 다.
         * 관련 저장물은 쓴 것(답변기가 준 순서), 나머지 후보(관련도순) 순으로 최대 [MAX_SOURCES] 개다.
         */
        fun compose(candidateIds: List<Long>, draft: ChatAnswerDraft): ChatAnswer {
            val cited = draft.citedItemIds.distinct().filter { it in candidateIds }
            if (cited.isEmpty()) return notFound()
            val related = candidateIds.distinct().filterNot { it in cited }
            val sources = (
                cited.map { ChatAnswerSource(it, cited = true) } +
                    related.map { ChatAnswerSource(it, cited = false) }
                )
                .take(MAX_SOURCES)
            return ChatAnswer(draft.content, sources)
        }
    }
}

/** 채팅이 답할 수 없는 질문의 종류. 이름이 지표 이벤트의 속성 값으로 저장된다(docs/metrics.md). */
enum class ChatUnsupportedQuestion {
    /** 담은 정보의 개수나 담은 순서를 묻는 질문. */
    COUNT_ORDER,
}

/** 답변의 관련 저장물. [cited] 가 거짓이면 찾았지만 답변에 쓰지 않은 것이다. */
data class ChatAnswerSource(val savedItemId: Long, val cited: Boolean)
