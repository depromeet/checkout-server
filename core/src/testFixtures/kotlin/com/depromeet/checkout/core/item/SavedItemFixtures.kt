package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.image.ImageKey
import com.depromeet.checkout.core.link.CollectLevel
import com.depromeet.checkout.core.link.Platform
import java.time.Instant
import java.util.UUID

/** 테스트용 저장물. 기본은 정리가 끝나고 제목 · 썸네일 · AI 카테고리가 있는 미확인 저장물이다. */
fun savedItem(
    id: Long? = null,
    memberId: Long = 1,
    originalUrl: String = "https://blog.example.com/${id ?: 0}",
    platform: Platform = Platform.BLOG,
    collectLevel: CollectLevel = CollectLevel.AUTO,
    memo: String? = null,
    memoWrittenAt: Instant? = null,
    title: String? = "제목",
    ogImageUrl: String? = "https://img.example.com/1.png",
    processStatus: ProcessStatus = ProcessStatus.DONE,
    failCode: ItemFailReason? = null,
    category: Category? = Category.CONTENT,
    categorySource: CategorySource? = category?.let { CategorySource.AI },
    summary: String? = null,
    version: Long = 0,
    confirmedAt: Instant? = null,
    bookmarkedAt: Instant? = null,
    videoStartSeconds: Int? = null,
    createdAt: Instant = Instant.parse("2026-12-01T00:00:00Z"),
    deletedAt: Instant? = null,
    imageId: UUID? = null,
    thumbnailKey: ImageKey? = null,
): SavedItem = SavedItem(
    id = id,
    memberId = memberId,
    originalUrl = originalUrl.takeIf { imageId == null },
    normalizedUrl = originalUrl.takeIf { imageId == null },
    normalizedUrlHash = originalUrl.takeIf { imageId == null }?.hashCode()?.toUInt()?.toString(16)?.padStart(64, '0'),
    platform = platform,
    collectLevel = collectLevel,
    memo = memo,
    memoWrittenAt = memoWrittenAt,
    title = title,
    ogImageUrl = ogImageUrl,
    processStatus = processStatus,
    failCode = failCode,
    category = category,
    categorySource = categorySource,
    summary = summary,
    categoryData = null,
    promptVersion = null,
    confirmedAt = confirmedAt,
    bookmarkedAt = bookmarkedAt,
    videoStartSeconds = videoStartSeconds,
    version = version,
    createdAt = createdAt,
    updatedAt = createdAt,
    deletedAt = deletedAt,
    imageId = imageId,
    thumbnailKey = thumbnailKey,
)
