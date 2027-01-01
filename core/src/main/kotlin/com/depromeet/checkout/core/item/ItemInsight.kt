package com.depromeet.checkout.core.item

import java.time.Duration

/**
 * 인사이트 한 줄(S-15, PRD INSIGHT-07). 최근 [PERIOD] 동안 가장 많이 담은 카테고리와 그 개수다.
 * [thumbnailUrls] 는 [count] 에 센 저장물 중 썸네일이 있는 것을 최근 저장순으로 [THUMBNAIL_SIZE] 개까지 담고, 없으면 비어 있다.
 */
data class ItemInsight(val category: Category, val count: Long, val thumbnailUrls: List<String>) {
    companion object {
        val PERIOD: Duration = Duration.ofDays(30)
        const val THUMBNAIL_SIZE = 3

        /** 이만큼 담은 카테고리가 있을 때만 보여 준다. */
        private const val MIN_COUNT = 3

        /** [counts] 에서 보여 줄 카테고리. 기타는 빼고, 개수가 같으면 [Category] 순서에서 앞의 것이다. 보여 줄 것이 없으면 null. */
        fun topCategory(counts: Map<Category, Long>): Category? = Category.entries
            .filter { it != Category.ETC && (counts[it] ?: 0) >= MIN_COUNT }
            .maxByOrNull { counts.getValue(it) }
    }
}
