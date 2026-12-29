package com.depromeet.checkout.core.metric

/**
 * 저장물을 어디서 열었는지(docs/metrics.md `entryPath`). 값 목록은 PRD OQ-07 이 닫힐 때까지 spec 의 제안값이다.
 * 이벤트마다 받는 값이 다르다: 원문 열기는 [DETAIL] · [CHAT], 조회 기록은 [DASHBOARD] · [COLLECTION] · [IMPORT_DETAIL], 이미지면 [CHAT] 도.
 */
enum class EntryPath {
    DASHBOARD,
    COLLECTION,
    CHAT,
    IMPORT_DETAIL,
    DETAIL,
    ;

    companion object {
        /** 모르는 값이면 null 이다. 모르는 값이 와도 요청은 받고 기록만 건너뛰려고 예외를 던지지 않는다. */
        fun from(value: String): EntryPath? = entries.find { it.name == value }
    }
}
