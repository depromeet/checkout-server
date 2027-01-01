package com.depromeet.checkout.core.item

import java.time.Instant
import java.util.UUID

interface ImportBatchRepository {
    /** 정리가 끝나지 않은 것은 회원마다 하나다. 부르는 쪽이 회원 행을 잠그고 [findUnfinished] 로 먼저 확인한다. */
    fun insert(batch: ImportBatch): ImportBatch

    fun findById(id: Long): ImportBatch?

    fun findByRequestId(memberId: Long, requestId: UUID): ImportBatch?

    /** 정리가 끝난 것을 아직 확인하지 않은 것. */
    fun findUnfinished(memberId: Long): ImportBatch?

    /** 가장 최근에 담은 것. */
    fun findLatest(memberId: Long): ImportBatch?

    /** 정리가 모두 끝난 시각을 남긴다. 이미 있으면 바꾸지 않는다. 갱신한 행 수를 돌려준다. */
    fun finish(id: Long, now: Instant): Int

    /** 사용자가 결과를 본 시각을 남긴다. 정리가 끝나지 않았거나 이미 있으면 바꾸지 않는다. 갱신한 행 수를 돌려준다. */
    fun confirm(id: Long, now: Instant): Int

    /** 탈퇴한 회원의 보관 기간이 끝나면 [memberId] 의 것을 모두 없앤다. */
    fun purge(memberId: Long): Int
}
