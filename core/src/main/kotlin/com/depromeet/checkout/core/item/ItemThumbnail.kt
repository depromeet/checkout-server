package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.image.ImageKey

/** 저장물에 복사해 둔 썸네일 파일([SavedItem.thumbnailKey]). */
data class ItemThumbnail(val savedItemId: Long, val key: ImageKey)
