package com.depromeet.checkout.core.item

/** 메모를 저장할 때 메모 자동 분류를 시작했는지(S-6 `classification`, PRD PROCESS-02). */
enum class MemoClassification {
    /** 시작했다. 같은 메모로 이미 분류하는 중이어도 같다 */
    STARTED,

    /** 하루 한도를 다 써서 메모만 저장했다. 저장물마다 한 번의 기회는 남는다 */
    LIMIT_REACHED,

    /** 분류할 대상이 아니다. 이미 한 번 썼거나, 직접 골랐거나, 메모를 지웠거나, 다시 정리하는 중이다 */
    NONE,
}

/** 메모 쓰기(S-6) 결과. [memo] 는 저장한 메모(앞뒤 공백을 뺀 값, 지웠으면 null)다. */
data class ItemMemoResult(val memo: String?, val classification: MemoClassification)

/** 메모를 바꾸며 만든 작업 ID 와 메모 자동 분류를 시작했는지. */
data class ItemMemoOutcome(val jobIds: List<Long>, val classification: MemoClassification)
