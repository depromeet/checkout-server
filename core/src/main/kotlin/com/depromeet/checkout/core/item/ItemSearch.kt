package com.depromeet.checkout.core.item

/**
 * 채팅 검색 설정. 값은 실행 모듈이 채운다(`item.search.*`).
 *
 * @property minSimilarity 질문 벡터와의 코사인 유사도가 이 값을 넘는 저장물만 관련 저장물로 본다.
 *   기본값은 실험(docs/llm-evaluation.md 9절)으로 정한 0.62 다
 */
data class ItemSearchSettings(val minSimilarity: Double) {
    init {
        require(minSimilarity in -1.0..1.0) { "기준값은 -1 ~ 1 이다" }
    }
}

/** 질문으로 찾은 저장물 하나(조회 모델). [keywords] 는 LLM 이 준 순서다. */
data class ItemSearchHit(val item: SavedItem, val keywords: List<String>, val similarity: Double)

/** 두 벡터의 코사인 유사도. 차원이 다르거나 영벡터면 null 이다. */
internal fun cosineSimilarity(a: FloatArray, b: FloatArray): Double? {
    if (a.size != b.size) return null
    var dot = 0.0
    var normA = 0.0
    var normB = 0.0
    for (i in a.indices) {
        dot += a[i] * b[i]
        normA += a[i] * a[i]
        normB += b[i] * b[i]
    }
    if (normA == 0.0 || normB == 0.0) return null
    return dot / (Math.sqrt(normA) * Math.sqrt(normB))
}
