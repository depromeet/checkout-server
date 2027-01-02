package com.depromeet.checkout.infra.storage.postgresql.item

import com.depromeet.checkout.core.image.ImageKey
import com.depromeet.checkout.core.item.ImportBatch
import com.depromeet.checkout.core.item.ItemImage
import com.depromeet.checkout.core.item.SavedItem
import com.depromeet.checkout.core.item.SavedItemEmbedding
import com.depromeet.checkout.core.item.SavedItemKeyword
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal fun SavedItemJpaEntity.toDomain() = SavedItem(
    id = id,
    memberId = memberId,
    originalUrl = originalUrl,
    normalizedUrl = normalizedUrl,
    normalizedUrlHash = normalizedUrlHash,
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
    categoryData = categoryData,
    promptVersion = promptVersion,
    confirmedAt = confirmedAt,
    bookmarkedAt = bookmarkedAt,
    videoStartSeconds = videoStartSeconds,
    version = version,
    createdAt = createdAt,
    updatedAt = updatedAt,
    deletedAt = deletedAt,
    imageId = imageId,
    thumbnailKey = thumbnailKey?.let(::ImageKey),
    viewCount = viewCount,
    lastViewedAt = lastViewedAt,
    saveRoute = saveRoute,
    importSource = importSource,
    importBatchId = importBatchId,
)

internal fun ImportBatchJpaEntity.toDomain() = ImportBatch(
    id = id,
    memberId = memberId,
    requestId = requestId,
    itemType = itemType,
    totalCount = totalCount,
    duplicateCount = duplicateCount,
    createdAt = createdAt,
    finishedAt = finishedAt,
    confirmedAt = confirmedAt,
)

internal fun ImportBatch.toEntity() = ImportBatchJpaEntity(
    id = id,
    memberId = memberId,
    requestId = requestId,
    itemType = itemType,
    totalCount = totalCount,
    duplicateCount = duplicateCount,
    createdAt = createdAt,
    finishedAt = finishedAt,
    confirmedAt = confirmedAt,
)

internal fun ItemImage.toEntity() = ItemImageJpaEntity(
    id = id,
    memberId = memberId,
    imageKey = key.value,
    contentHash = contentHash,
    createdAt = createdAt,
)

internal fun ItemImageJpaEntity.toDomain() = ItemImage(
    id = id,
    memberId = memberId,
    key = ImageKey(imageKey),
    contentHash = contentHash,
    createdAt = createdAt,
)

internal fun SavedItemKeywordJpaEntity.toDomain() = SavedItemKeyword(
    savedItemId = savedItemId,
    keyword = keyword,
    sortOrder = sortOrder.toInt(),
    createdAt = createdAt,
)

internal fun SavedItemKeyword.toEntity() = SavedItemKeywordJpaEntity(
    id = null,
    savedItemId = savedItemId,
    keyword = keyword,
    sortOrder = sortOrder.toShort(),
    createdAt = createdAt,
)

internal fun SavedItemEmbedding.toEntity() = SavedItemEmbeddingJpaEntity(
    savedItemId = savedItemId,
    memberId = memberId,
    embedding = vector.toLittleEndianBytes(),
    dimension = dimension,
    embeddingModel = embeddingModel,
    savedItemVersion = savedItemVersion,
    createdAt = createdAt,
)

internal fun SavedItemEmbeddingJpaEntity.toDomain() = SavedItemEmbedding(
    savedItemId = savedItemId,
    memberId = memberId,
    vector = embedding.toFloatArray(),
    embeddingModel = embeddingModel,
    savedItemVersion = savedItemVersion,
    createdAt = createdAt,
)

private fun FloatArray.toLittleEndianBytes(): ByteArray {
    val buffer = ByteBuffer.allocate(size * Float.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
    forEach { buffer.putFloat(it) }
    return buffer.array()
}

private fun ByteArray.toFloatArray(): FloatArray {
    val buffer = ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
    return FloatArray(buffer.remaining()).also { buffer.get(it) }
}
