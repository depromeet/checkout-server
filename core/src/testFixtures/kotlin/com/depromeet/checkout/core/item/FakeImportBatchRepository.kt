package com.depromeet.checkout.core.item

import java.time.Instant
import java.util.UUID

/** [ImportBatchRepository] 의 가짜 구현. 두 유일 인덱스에 걸리면 실제 구현처럼 실패한다. */
class FakeImportBatchRepository : ImportBatchRepository {
    private val batches = linkedMapOf<Long, ImportBatch>()
    private var nextId = 1L

    override fun insert(batch: ImportBatch): ImportBatch {
        check(findByRequestId(batch.memberId, batch.requestId) == null) { "같은 요청 번호가 있다" }
        check(findUnfinished(batch.memberId) == null) { "정리가 끝나지 않은 것이 있다" }
        return batch.copy(id = nextId++).also { batches[it.id!!] = it }
    }

    override fun findById(id: Long): ImportBatch? = batches[id]

    override fun findByRequestId(memberId: Long, requestId: UUID): ImportBatch? =
        batches.values.find { it.memberId == memberId && it.requestId == requestId }

    override fun findUnfinished(memberId: Long): ImportBatch? =
        batches.values.find { it.memberId == memberId && it.finishedAt == null }

    override fun findLatest(memberId: Long): ImportBatch? = batches.values.lastOrNull { it.memberId == memberId }

    override fun finish(id: Long, now: Instant): Int =
        update(id, { it.finishedAt == null }) { it.copy(finishedAt = now) }

    override fun confirm(id: Long, now: Instant): Int =
        update(id, { it.finishedAt != null && it.confirmedAt == null }) { it.copy(confirmedAt = now) }

    override fun purge(memberId: Long): Int {
        val ids = batches.values.filter { it.memberId == memberId }.map { it.id!! }
        ids.forEach(batches::remove)
        return ids.size
    }

    private fun update(id: Long, condition: (ImportBatch) -> Boolean, change: (ImportBatch) -> ImportBatch): Int {
        val batch = batches[id]?.takeIf(condition) ?: return 0
        batches[id] = change(batch)
        return 1
    }
}
