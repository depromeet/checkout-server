package com.depromeet.checkout.core.member

/**
 * 회원이 외부 AI 전송에 동의했을 때 이어서 할 일. 회원 기능이 다른 기능을 참조하지 않도록 할 일이 있는 기능이 구현한다.
 * 지금은 저장물(`ItemService`)이 정리 전에 멈춘 저장물의 정리를 이어 간다.
 *
 * 약관 동의를 받은 뒤 외부 AI 로 보내도 되는 회원([Member.isAiTransferAllowed])이면 부른다. 이미 동의한 회원이 다시 동의하거나
 * 다른 약관에만 동의해도 부르므로, 여러 번 불러도 되는 일이어야 한다.
 */
fun interface AiTransferConsentListener {
    /** 동의 기록을 커밋한 뒤 트랜잭션 밖에서 부른다. 실패하면 동의 요청도 실패로 끝나고, 다시 동의하면 다시 부른다. */
    fun onAiTransferAgreed(memberId: Long)
}
