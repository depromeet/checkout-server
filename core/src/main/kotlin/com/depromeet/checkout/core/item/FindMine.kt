package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.error.AppException

// 내 저장물 찾기. 사용자 요청으로 저장물을 읽는 곳은 이 파일의 함수를 쓴다. 누구 것인지 · 살아 있는지는 [SavedItem] 이 판정한다.
// 다른 회원의 저장물은 없는 것과 같게 다룬다. 워커가 작업 대상을 읽는 곳과, 내 저장물인지 이미 확인한 뒤 다시 읽는
// 곳([ItemWriteService.changeMemo] 등)은 쓰지 않는다.
// 채팅이 묻는 ID 목록의 요약([ItemService.summaries])도 지운 저장물까지 주는 조회라 쓰지 않는다.

/** [memberId] 의 지우지 않은 저장물. 없거나 다른 회원의 것이거나 지웠으면 null 이다. */
internal fun SavedItemRepository.findMine(memberId: Long, itemId: Long): SavedItem? =
    findById(itemId)?.takeIf { it.isOwnedBy(memberId) && it.isAlive() }

/** [findMine] 이 없으면 [ItemError.ITEM_NOT_FOUND] 다. */
internal fun SavedItemRepository.getMine(memberId: Long, itemId: Long): SavedItem =
    findMine(memberId, itemId) ?: throw itemNotFound(memberId, itemId)

/**
 * [memberId] 의 저장물. 지운 것도 준다. 없거나 다른 회원의 것이면 [ItemError.ITEM_NOT_FOUND] 다.
 * 이미 지운 내 저장물의 삭제가 성공(204)으로 끝나야 하는 [ItemService.delete] 만 쓴다.
 */
internal fun SavedItemRepository.getMineIncludingDeleted(memberId: Long, itemId: Long): SavedItem =
    findById(itemId)?.takeIf { it.isOwnedBy(memberId) } ?: throw itemNotFound(memberId, itemId)

/**
 * [itemIds] 중 [memberId] 의 지우지 않은 저장물을 [itemIds] 순서로 준다. 없는 것 · 지운 것 · 다른 회원의 것은 404 없이 뺀다
 * (spec `be/api-import.md` I-5). 한 번에 읽으려고 거르는 조건은 저장소 쿼리([SavedItemRepository.findMineByIds])에 있다.
 */
internal fun SavedItemRepository.findAllMine(memberId: Long, itemIds: List<Long>): List<SavedItem> {
    val found = findMineByIds(memberId, itemIds).associateBy { it.id!! }
    return itemIds.mapNotNull { found[it] }
}

private fun itemNotFound(memberId: Long, itemId: Long) =
    AppException(ItemError.ITEM_NOT_FOUND, "memberId=$memberId, savedItemId=$itemId")
