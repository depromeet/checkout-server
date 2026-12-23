package com.depromeet.checkout.core.metric

/** 메모리에 탈퇴 사유를 쌓는 [WithdrawalReasonRepository]. [failing] 이 참이면 저장할 때 예외를 던진다(DB 장애 흉내). */
class FakeWithdrawalReasonRepository : WithdrawalReasonRepository {
    private val records = mutableListOf<WithdrawalReasonRecord>()
    var failing = false

    override fun save(record: WithdrawalReasonRecord) {
        check(!failing) { "탈퇴 사유 저장 실패(테스트): ${record.reasons}" }
        records += record
    }

    /** 테스트 확인용: 저장한 사유 전체. */
    fun all(): List<WithdrawalReasonRecord> = records.toList()
}
