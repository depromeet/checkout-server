package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.common.error.CommonError
import java.time.Instant
import java.util.UUID

/**
 * 링크나 이미지를 여러 개 한 번에 담은 것(I-7). 담은 저장물은 [SavedItem.importBatchId] 로 가리킨다.
 * 정리가 얼마나 끝났는지는 저장물과 처리 작업에서 세고, 모두 끝난 뒤에는 [finishedAt] 만 본다. 그 뒤 다시 정리해도 끝난 것이다.
 */
data class ImportBatch(
    val id: Long?,
    val memberId: Long,
    /** 화면이 만든 요청 번호. 응답을 받지 못해 다시 보내도 두 번 담지 않는다. */
    val requestId: UUID,
    val itemType: ItemType,
    /** 새로 담은 수. */
    val totalCount: Int,
    /** 이미 담았거나 요청 안에서 겹쳐 뺀 수. */
    val duplicateCount: Int,
    val createdAt: Instant,
    /** 정리가 모두 끝난 것을 확인한 시각. */
    val finishedAt: Instant? = null,
    /** 사용자가 완료 배너에서 결과를 본 시각(I-9). */
    val confirmedAt: Instant? = null,
) {
    init {
        require(totalCount >= 1) { "하나도 담지 않은 요청은 남기지 않는다" }
        require(duplicateCount >= 0) { "겹친 수는 0 이상이다" }
        require(confirmedAt == null || finishedAt != null) { "정리가 끝나야 확인할 수 있다" }
    }
}

/**
 * 한 번에 담기 요청(I-7). 약관 동의(403)를 형식(400)보다 먼저 보려고 받은 값을 그대로 담는다. 형식은 [checkedRequestId] 가 본다.
 * [source] 는 지표에만 쓰고, 모르는 값이면 부르는 쪽이 null 로 바꾼다.
 */
data class ImportBatchRequest(
    val requestId: String?,
    val itemType: ItemType?,
    val urls: List<String?>?,
    val imageIds: List<String?>?,
    val source: ImportSource?,
) {
    /** 형식을 확인하고 요청 번호를 준다. 개수는 종류마다 [settings] 의 한도까지다. */
    fun checkedRequestId(settings: ItemLimitSettings): UUID {
        val id = requestId?.let { runCatching { UUID.fromString(it) }.getOrNull() } ?: throw invalid("requestId")
        val valid = when (itemType) {
            ItemType.LINK -> imageIds == null && urls.orEmpty().size in 1..settings.linkWeekly
            ItemType.IMAGE -> urls == null && imageIds.orEmpty().size in 1..settings.imageBatch
            null -> false
        }
        if (!valid) throw invalid("type=$itemType, links=${urls?.size}, imageIds=${imageIds?.size}")
        return id
    }

    private fun invalid(detail: String) = AppException(CommonError.INVALID_INPUT, detail)
}

enum class ImportBatchStatus {
    /** 정리하는 중. */
    PROCESSING,

    /** 모두 끝남. 자동으로 한 번 더 정리하는 것은 기다리지 않는다. */
    DONE,
}

/** 한 번에 담은 것의 진행 상황(I-7 · I-8 의 `ImportBatch`). */
data class ImportBatchProgress(
    val batchId: Long,
    val itemType: ItemType,
    val status: ImportBatchStatus,
    val totalCount: Int,
    /** 정리가 끝난 수. 실패, 자동으로 한 번 더 정리하는 것, 정리하는 중에 지운 것도 센다. 줄지 않는다. */
    val finishedCount: Int,
    /** 지금 정리 실패인 수. 자동으로 한 번 더 정리하는 것은 세지 않는다. */
    val failedCount: Int,
    /** 지금 확인이 필요한 정보(S-13) 수. */
    val attentionCount: Int,
    val createdAt: Instant,
)

/** I-7 결과. 모두 겹쳐 담지 않았으면 [batch] 가 null 이다. [created] 는 이번 요청으로 새로 담았는지다. */
data class ImportBatchSaveResult(
    val batch: ImportBatchProgress?,
    val created: Boolean,
    val duplicateCount: Int,
    val limit: ItemDailyLimit,
)

/** [ItemWriteService.saveBatch] 의 결과. [used] 는 [countedAt] 이 든 주에 담은 [itemType] 의 수다. */
data class ImportBatchOutcome(
    val batch: ImportBatch?,
    val created: Boolean,
    val duplicateCount: Int,
    val itemType: ItemType,
    val used: Int,
    val countedAt: Instant,
)
