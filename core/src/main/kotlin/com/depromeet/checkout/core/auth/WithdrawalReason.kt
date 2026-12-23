package com.depromeet.checkout.core.auth

/** 탈퇴 사유(PRD COMMON-04). 하나 이상 고르고, 직접 입력하는 칸은 없다. 이름이 그대로 API 값이자 저장하는 사유 코드다. */
enum class WithdrawalReason {
    /** 담아둔 정보가 잘 정리되지 않아요 */
    ITEMS_POORLY_ORGANIZED,

    /** 채팅으로 원하는 정보를 찾기 어려워요 */
    CHAT_HARD_TO_FIND,

    /** 찾은 답변이 정확하지 않아요 */
    ANSWER_INACCURATE,

    /** 생각보다 자주 쓰지 않게 돼요 */
    USE_LESS_THAN_EXPECTED,

    /** 다른 서비스를 쓰고 있어요 */
    USING_OTHER_SERVICE,

    /** 기타 */
    OTHER,
}
