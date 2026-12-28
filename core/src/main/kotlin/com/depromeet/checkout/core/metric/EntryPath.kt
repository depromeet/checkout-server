package com.depromeet.checkout.core.metric

/**
 * 저장물을 어디서 열었는지(docs/metrics.md `entryPath`). 값 이름은 아직 spec 의 제안값이다.
 * 이벤트마다 받는 값이 다르다: 원문 열기는 [DETAIL] · [CHAT], 조회 기록은 [DETAIL] · [CHAT] 을 뺀 나머지이고 이미지면 [CHAT] 도.
 */
enum class EntryPath {
    /** 대시보드의 최근 담아둔 정보. */
    DASHBOARD,

    /** 컬렉션 전체 목록. */
    COLLECTION,

    /** 카테고리별 목록. */
    CATEGORY,

    /** 북마크 목록. */
    BOOKMARK,

    /** 확인이 필요한 정보 목록. */
    ATTENTION,

    /** 이미 담은 것을 다시 담았을 때 안내의 [보러가기]. 웹과 앱 공유 시트가 같은 값을 보낸다. */
    DUPLICATE,

    /** 채팅. */
    CHAT,

    /** 가져오기 탭. */
    IMPORT_DETAIL,

    /** 저장물 상세의 원문 보기. */
    DETAIL,
    ;

    companion object {
        private val LOGGABLE = Regex("[A-Z_]{1,30}")

        /** 모르는 값이면 null 이다. 모르는 값이 와도 요청은 받고 기록만 건너뛰려고 예외를 던지지 않는다. */
        fun from(value: String): EntryPath? = entries.find { it.name == value }

        /**
         * 받은 값을 로그에 적어도 되면 그대로, 아니면 null 이다. 웹이 새 화면의 값을 먼저 보낸 것인지 알아볼 수 있게, 값 이름의 모양
         * (영문 대문자와 `_`, 30자 이하)만 적는다. 그 밖의 글자는 사용자가 쓴 내용일 수 있어 적지 않는다.
         */
        fun loggable(value: String): String? = value.takeIf(LOGGABLE::matches)
    }
}
