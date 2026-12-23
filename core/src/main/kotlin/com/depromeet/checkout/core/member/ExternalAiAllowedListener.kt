package com.depromeet.checkout.core.member

/**
 * 회원이 약관에 동의해 외부 AI 로 보낼 수 있을 때 이어서 할 일. 회원 기능이 다른 기능을 참조하지 않도록 할 일이 있는 기능이 구현한다.
 * 이미 보낼 수 있던 회원이 다시 동의해도 부르므로, 여러 번 불러도 되는 일이어야 한다.
 */
fun interface ExternalAiAllowedListener {
    /** 동의 기록을 커밋한 뒤 트랜잭션 밖에서 부른다. 실패하면 동의 요청도 실패로 끝나고, 다시 동의하면 다시 부른다. */
    fun onExternalAiAllowed(memberId: Long)
}
