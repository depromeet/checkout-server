package com.depromeet.checkout.core.chat

/**
 * 답변의 관련 저장물 하나. [cited] 는 답변을 만드는 데 실제로 썼는지다. 쓰지 않은 것은 화면에서 "관련 자료"로 보인다.
 * [sortOrder] 는 쓴 것이 먼저(답변기가 준 순서), 그다음 관련 자료(관련도순)다.
 */
data class ChatMessageReference(
    val chatMessageId: Long,
    val savedItemId: Long,
    val sortOrder: Int,
    val cited: Boolean,
) {
    init {
        require(sortOrder >= 0) { "순서는 0 이상이다" }
    }
}
