package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.KoreanDay
import com.depromeet.checkout.core.link.CollectLevel
import java.time.Instant

// 컬렉션 · 가져오기 화면이 그리는 저장물 상태(spec `be/api-collection.md`, `be/api-import.md`). 값을 정하는 규칙은 core 에 둔다.

/** S-2 목록의 필터. 세 목록 모두 저장한 시각 순이다. */
enum class ItemFilter { ALL, UNCONFIRMED, BOOKMARKED }

/** I-2 정리 상태 목록의 필터. 두 목록 모두 저장한 시각 순이다. */
enum class ImportFilter {
    /** 정리와 분류가 정상으로 끝나지 않은 저장물: 정리 전, 정리 중, 옛 앱이 카테고리 없이 남긴 정리 실패 · 정리 완료. */
    ALL,

    /** 정리가 끝났고 카테고리가 없는 저장물. 카테고리를 정하지 못하면 기타로 두므로(PRD PROCESS-02) 옛 앱이 남긴 것만 들어간다. */
    UNCLASSIFIED,
}

/** 확인이 필요한 정보(S-13)의 묶음. 어느 묶음에 드는지는 [SavedItem.attentionGroup] 이 정한다. */
enum class AttentionGroup {
    /** "정리하지 못했어요": 일시적 오류나 하루 한도 초과로 정리에 실패한 것 */
    RETRY,

    /** "메모가 필요해요": 내용을 읽지 못해 링크만 남은 것 */
    MEMO,
}

/** 저장물 카드 유형 (PRD 4-3). 서버가 정한다. */
enum class ItemCardType {
    /** 제목 + 썸네일 */
    A,

    /** 제목만 */
    B,

    /** 제목 없음 */
    C,
    ;

    companion object {
        fun of(title: String?, thumbnailUrl: String?): ItemCardType = when {
            title.isNullOrBlank() -> C
            thumbnailUrl.isNullOrBlank() -> B
            else -> A
        }
    }
}

/**
 * S-3 `linkOnly`("링크만 저장된 자료예요"). 정리가 끝난 [CollectLevel.LINK_MEMO] 저장물이다.
 * 요청하지 않는 링크와 원문에 접근할 수 없는 링크(비공개 · 없는 페이지 · 접근 거절)다. 사이트 이름이 제목인 지원하지 않는 링크(B 카드)도 들어가서, 제목이 없는 C 카드와 기준이 다르다. 정리 실패는 정리 실패 화면을 따른다.
 */
fun isLinkOnly(processStatus: ProcessStatus, collectLevel: CollectLevel): Boolean =
    processStatus == ProcessStatus.DONE && collectLevel == CollectLevel.LINK_MEMO

/** 정리 실패 원인 (PRD 4-1 정리 실패). `saved_item.fail_code` 에 이 이름을 저장한다. */
enum class ItemFailReason {
    /** 일시적 오류. 마감([ProcessingDeadline])이 지나도 끝나지 않은 것도 들어간다. */
    TEMPORARY,

    /** 원문 접근 제한. 이제 만들지 않는 값이다. 접근할 수 없는 링크는 링크만 저장된 자료로 끝나([isLinkOnly]), 옛 앱이 남긴 저장물에만 있다. 다시 정리할 수 없다. */
    ACCESS_DENIED,

    /** 하루 한도 초과(정리 한도). 실패한 날에는 다시 정리할 수 없다. */
    DAILY_LIMIT,
}

/** S-3 [다시 정리하기] 버튼 상태. 위에 있는 값이 먼저다. */
enum class ItemRetryState {
    /** 로딩, 비활성: 카테고리가 있는 정리 실패 저장물을 다시 정리하는 중([RetryProgress]) */
    IN_PROGRESS,

    /** 버튼 없음: 정리 실패가 아님, 원문 접근 제한(ACCESS_DENIED) */
    HIDDEN,

    /** 비활성과 이유: 하루 한도 초과(DAILY_LIMIT)로 실패한 날. 한국 시간 자정에 풀린다 */
    WAIT_NEXT_DAY,

    /** 비활성과 이유: 오늘 다시 정리 5번을 다 씀 */
    LIMIT_REACHED,

    /** 누를 수 있음: 일시적 오류, 하루 한도 초과로 실패하고 날이 지남 */
    AVAILABLE,
    ;

    companion object {
        /**
         * [failReason] 은 정리 실패 원인(정리 실패가 아니면 null), [failedToday] 는 정리 한도로 실패한 날이 오늘인지,
         * [limitReached] 는 오늘 다시 정리를 다 썼는지, [inProgress] 는 카테고리가 있는 정리 실패 저장물을 다시 정리하는 중인지다.
         * 다시 정리(I-3)의 409 · 429 판정도 이 순서를 따라, 둘 다 걸리면 409 다. 다시 정리하는 중도 409 다.
         */
        fun of(
            failReason: ItemFailReason?,
            failedToday: Boolean,
            limitReached: Boolean,
            inProgress: Boolean = false,
        ): ItemRetryState = when {
            failReason == null -> HIDDEN
            inProgress -> IN_PROGRESS
            failReason == ItemFailReason.ACCESS_DENIED -> HIDDEN
            failReason == ItemFailReason.DAILY_LIMIT && failedToday -> WAIT_NEXT_DAY
            limitReached -> LIMIT_REACHED
            else -> AVAILABLE
        }

        /** [failedAt](마지막으로 실패한 정리 작업이 끝난 시각)이 [now] 와 같은 한국 날짜인가. */
        fun failedToday(failedAt: Instant?, now: Instant): Boolean =
            failedAt != null && !failedAt.isBefore(KoreanDay.start(now))
    }
}

/** S-3 마지막 재분류 결과(`reclassifyResult`). 결과가 없으면 null 이다. */
enum class LastReclassifyResult {
    /** 자동 분류가 끝났는데 카테고리가 없음. 카테고리를 정하지 못하면 기타로 두므로 옛 앱이 카테고리 없이 남긴 저장물에만 나온다 */
    NOT_FOUND,

    /** 자동 분류 작업이 실패했거나 시간([ReclassifyTimeLimit.endsAt]) 안에 끝나지 않음 */
    ERROR,
}

/** S-3 재분류 버튼 상태(spec `be/api-collection.md` S-3 `reclassify`). */
enum class ItemReclassifyState {
    /** 버튼 없음: 카테고리를 직접 고름, AI 가 기타가 아닌 카테고리로 분류함, 정리 실패 */
    HIDDEN,

    /** 비활성과 안내: 정리 전 · 정리 중 */
    NOT_READY,

    /** 로딩 "분류 중", 비활성: 재분류 중. 정리 실패 저장물이면 메모 자동 분류 중 */
    IN_PROGRESS,

    /** 비활성과 안내 "메모를 수정하면 다시 분류할 수 있어요.": 마지막 분류 뒤에 메모를 쓰거나 고치지 않음. 메모가 없을 때도 같다 */
    MEMO_NOT_CHANGED,

    /** 비활성과 이유: 오늘 재분류 5번을 다 씀 */
    LIMIT_REACHED,

    /** 누를 수 있음: 정리가 끝났고 AI 가 고른 기타인 저장물이고, 마지막 분류 뒤에 메모를 쓰거나 고침 */
    AVAILABLE,
    ;

    companion object {
        /**
         * [reclassifying] 은 재분류 · 메모 자동 분류 중인지([ReclassifyProgress]), [lastClassifiedAt] 은 마지막 분류가 끝난 시각,
         * [limitReached] 는 오늘 재분류를 다 썼는지다. 분류 중에 카테고리를 직접 고르면 고른 값을 따르므로 버튼이 없다.
         * spec 표의 순서(분류 중 → 버튼 없음 → 준비 전 → 메모 → 한도 → 가능)를 따르되, 직접 고른 카테고리는 분류 중보다 먼저 본다.
         */
        fun of(
            item: SavedItem,
            reclassifying: Boolean,
            lastClassifiedAt: Instant?,
            limitReached: Boolean,
        ): ItemReclassifyState = when {
            !item.hasReclassifiableCategory() && !item.isAutoClassifyTarget() -> HIDDEN
            reclassifying -> IN_PROGRESS
            item.processStatus == ProcessStatus.FAILED -> HIDDEN
            item.processStatus == ProcessStatus.PENDING || item.processStatus == ProcessStatus.PROCESSING -> NOT_READY
            !item.memoWrittenAfter(lastClassifiedAt) -> MEMO_NOT_CHANGED
            limitReached -> LIMIT_REACHED
            else -> AVAILABLE
        }
    }
}
