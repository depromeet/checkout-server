package com.depromeet.checkout.core.member

/**
 * 탈퇴한 회원의 보관 기간이 끝났을 때 할 일. 회원 기능이 다른 기능을 참조하지 않도록 지울 데이터가 있는 기능이 구현한다.
 * 지금은 저장물(`ItemService`)과 채팅(`ChatService`)이 자기 데이터를 지운다.
 *
 * 회원 행은 모든 구현이 성공한 뒤에 지운다. 하나라도 실패하면 회원 행이 남아 다음 날 모두 다시 부르므로,
 * 이미 지운 회원에 다시 불러도 되는 일이어야 한다.
 */
fun interface MemberRetentionExpiredListener {
    /** 트랜잭션 밖에서 부른다. 함께 지워야 하는 것은 구현이 한 트랜잭션으로 묶는다. 실패하면 예외를 던진다. */
    fun onMemberRetentionExpired(memberId: Long)
}
