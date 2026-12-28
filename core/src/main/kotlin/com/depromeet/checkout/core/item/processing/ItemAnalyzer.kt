package com.depromeet.checkout.core.item.processing

import com.depromeet.checkout.core.item.Category

/**
 * 수집한 내용과 메모로 카테고리 · 요약 · 주제어 · 상세 정보를 뽑는다(외부 LLM 호출). 구현은 infra 의 `external/llm` 에 둔다.
 *
 * 구현은 `LlmService` 를 거쳐 사용량 상한 검사와 사용량 기록(ANALYZE)을 한다. LLM 오류는 `LlmError` 의
 * `AppException` 으로 던지고, 응답 형식이 틀리면 `LlmError.LLM_UNAVAILABLE` 로 던진다.
 */
interface ItemAnalyzer {
    fun analyze(request: AnalysisRequest): ItemAnalysis
}

/**
 * 분석 재료. 수집한 텍스트가 없으면 [title] · [author] · [description] · [body] 가 모두 null 이고 [memo] 만 있다.
 * 모두 사용자 데이터라 로그에 남기지 않는다.
 */
data class AnalysisRequest(
    val memberId: Long,
    val processingJobId: Long,
    /** 링크 주소. 이미지 저장물이면 null 이다. */
    val url: String?,
    val title: String?,
    val author: String?,
    val description: String?,
    val body: String?,
    val memo: String?,
    /** 글을 받은 인스타그램 게시물 · 릴스인지. 그러면 [body] 가 게시물 글이고, 카드 제목도 만든다([ItemAnalysis.title]). */
    val instagramPost: Boolean = false,
) {
    /** 수집한 텍스트가 있는지. 없으면 메모로만 분석한다. */
    val hasText: Boolean get() = listOf(title, description, body).any { !it.isNullOrBlank() }

    init {
        require(hasText || !memo.isNullOrBlank()) { "수집한 텍스트나 메모 중 하나는 있어야 한다" }
    }
}

/**
 * 분석 결과. [keywords] 는 LLM 이 준 순서다. [categoryData] 는 [category] 의 속성 키만 담는다.
 * [title] 은 [AnalysisRequest.instagramPost] 면 반드시 있고, 아니면 null 이다.
 */
data class ItemAnalysis(
    val category: Category,
    val summary: String?,
    val keywords: List<String>,
    val categoryData: Map<String, String>?,
    val promptVersion: String,
    val title: String? = null,
)
