package com.depromeet.checkout.infra.storage.postgresql.chat

import com.depromeet.checkout.core.chat.Chat
import com.depromeet.checkout.core.chat.ChatMessage
import com.depromeet.checkout.core.chat.ChatMessageReference

internal fun Chat.toEntity() = ChatJpaEntity(
    id = id,
    memberId = memberId,
    title = title,
    createdAt = createdAt,
    deletedAt = deletedAt,
)

internal fun ChatJpaEntity.toDomain() = Chat(
    id = id,
    memberId = memberId,
    title = title,
    createdAt = createdAt,
    deletedAt = deletedAt,
)

internal fun ChatMessage.toEntity() = ChatMessageJpaEntity(
    id = id,
    chatId = chatId,
    role = role,
    content = content,
    status = status,
    failCode = failCode,
    attempt = attempt,
    createdAt = createdAt,
    updatedAt = updatedAt,
)

internal fun ChatMessageJpaEntity.toDomain() = ChatMessage(
    id = id,
    chatId = chatId,
    role = role,
    content = content,
    status = status,
    failCode = failCode,
    attempt = attempt,
    createdAt = createdAt,
    updatedAt = updatedAt,
)

internal fun ChatMessageReference.toEntity() = ChatMessageReferenceJpaEntity(
    chatMessageId = chatMessageId,
    savedItemId = savedItemId,
    sortOrder = sortOrder.toShort(),
    cited = cited,
)

internal fun ChatMessageReferenceJpaEntity.toDomain() = ChatMessageReference(
    chatMessageId = chatMessageId,
    savedItemId = savedItemId,
    sortOrder = sortOrder.toInt(),
    cited = cited,
)
