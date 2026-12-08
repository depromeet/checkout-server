package com.depromeet.checkout.core.metric

import java.time.Instant

interface BehaviorEventRepository {
    fun save(event: BehaviorEvent)

    /**
     * 같은 회원의 같은 이벤트가 [since] 이후에 없을 때만 저장하고, 저장했으면 참을 돌려준다.
     * 동시에 불러도 하나만 저장한다. 하루에 한 번만 남기는 이벤트(`user_active`)에 쓴다.
     */
    fun saveIfAbsentSince(event: BehaviorEvent, since: Instant): Boolean
}
