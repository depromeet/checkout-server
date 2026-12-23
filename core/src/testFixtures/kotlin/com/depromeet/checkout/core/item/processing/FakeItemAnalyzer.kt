package com.depromeet.checkout.core.item.processing

import com.depromeet.checkout.core.item.Category

/** 정해 둔 분석 결과를 돌려주는 [ItemAnalyzer]. [failWith] 를 주면 그 예외를 던진다. */
class FakeItemAnalyzer(
    var analysis: ItemAnalysis = ItemAnalysis(
        category = Category.PLACE,
        summary = "성수동 카페 소개",
        keywords = listOf("성수동", "카페"),
        categoryData = mapOf("place_name" to "카페 성수"),
        promptVersion = "test-v1",
    ),
) : ItemAnalyzer {
    var failWith: RuntimeException? = null

    /** 테스트 확인용: 받은 요청. */
    val requests = mutableListOf<AnalysisRequest>()

    override fun analyze(request: AnalysisRequest): ItemAnalysis {
        requests += request
        failWith?.let { throw it }
        return analysis
    }
}
