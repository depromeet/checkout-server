package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.link.CollectLevel
import java.time.Instant

// 다른 기능(채팅)이 저장물을 물을 때 돌려주는 조회 모델.

/** 회원의 저장물 상태. 지운 저장물은 세지 않는다. */
data class MemberItemState(
    val hasItems: Boolean,
    /** 정리 전 · 정리 중([SavedItem.BEING_PROCESSED])인 저장물이 있는지. */
    val hasProcessingItems: Boolean,
)

/**
 * 저장물 하나의 지금 값. 지운 저장물도 [deleted] 와 [savedAt] 을 주고, [title] · [memo] · [originalUrl] 은 null, [memoOnly] 는 거짓이다.
 */
data class ItemSummary(
    val savedItemId: Long,
    val title: String?,
    val memo: String?,
    /** 내용 없이 메모만 있는 저장물. */
    val memoOnly: Boolean,
    val savedAt: Instant,
    /** 원문 보기 주소. 유튜브 시작 시점은 저장물 상세와 같이 [OriginalUrl.withStart] 로 붙인다. */
    val originalUrl: String?,
    val deleted: Boolean,
) {
    companion object {
        /** 링크만 저장된 저장물도 메모를 지웠으면 메모만 있는 저장물이 아니다. */
        fun of(item: SavedItem): ItemSummary {
            val id = checkNotNull(item.id) { "저장한 저장물만 요약할 수 있다" }
            if (!item.isAlive()) {
                return ItemSummary(id, null, null, memoOnly = false, item.createdAt, null, deleted = true)
            }
            return ItemSummary(
                savedItemId = id,
                title = item.title,
                memo = item.memo,
                memoOnly = item.collectLevel == CollectLevel.LINK_MEMO && item.memo != null,
                savedAt = item.createdAt,
                originalUrl = OriginalUrl.withStart(item.originalUrl, item.platform, item.videoStartSeconds),
                deleted = false,
            )
        }
    }
}
