package com.depromeet.checkout.core.chat

import java.time.Instant

interface ChatRepository {
    /** 같은 회원의 살아 있는(지우지 않은) 대화가 이미 있으면 유일 제약 위반으로 실패한다. */
    fun save(chat: Chat): Chat

    fun findById(id: Long): Chat?

    /** 회원의 살아 있는 대화. */
    fun findActive(memberId: Long): Chat?

    /** 회원의 살아 있는 대화를 잠그고(`for update`) 돌려준다. 호출한 쪽의 트랜잭션 안에서 부른다. */
    fun lockActive(memberId: Long): Chat?

    /** 살아 있는 대화가 없으면 만들고, 잠가서 돌려준다. 동시에 불러도 대화는 하나만 생긴다. 호출한 쪽의 트랜잭션 안에서 부른다. */
    fun lockOrCreateActive(memberId: Long, now: Instant): Chat

    /** 대화를 지운다(`deleted_at`). 이미 지웠으면 아무것도 하지 않는다. */
    fun delete(chatId: Long, now: Instant)

    // 아래 둘은 탈퇴한 회원의 보관 기간이 끝나 데이터를 지울 때만 부른다.

    /** [memberId] 의 모든 대화 ID. 지운 것도 들어 있다. */
    fun findIdsIncludingDeleted(memberId: Long): List<Long>

    /** [memberId] 의 대화 행을 지운 것까지 모두 없앤다. 메시지는 [ChatMessageRepository.purge] 로 먼저 없앤다. 없앤 수를 돌려준다. */
    fun purge(memberId: Long): Int
}
