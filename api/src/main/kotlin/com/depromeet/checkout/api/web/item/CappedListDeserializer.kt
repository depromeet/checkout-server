package com.depromeet.checkout.api.web.item

import com.depromeet.checkout.core.item.ItemService
import tools.jackson.core.JsonParser
import tools.jackson.core.JsonToken
import tools.jackson.databind.DeserializationContext
import tools.jackson.databind.deser.std.StdDeserializer
import tools.jackson.databind.exc.MismatchedInputException

/**
 * 링크나 이미지 목록(I-6 · I-7)을 하나씩 읽다가 한도([ItemService.LINK_CHECK_MAX])를 넘으면 나머지를 읽지 않고 거절한다.
 * 다 읽고 나서 세면 짧은 글자로 채운 본문이 수십만 개의 객체가 되어 앱 메모리가 바닥난다. API 마다 더 작은 한도는 서비스가 본다.
 *
 * 원소는 앱의 역직렬화기로 읽어 NUL 문자 거절도 그대로 걸린다.
 */
abstract class CappedListDeserializer<T : Any>(private val elementType: Class<T>) :
    StdDeserializer<List<T?>>(List::class.java) {
    override fun deserialize(p: JsonParser, ctxt: DeserializationContext): List<T?> {
        if (!p.isExpectedStartArrayToken) throw ctxt.wrongTokenException(p, handledType(), JsonToken.START_ARRAY, null)
        val elements = mutableListOf<T?>()
        while (p.nextToken() != JsonToken.END_ARRAY) {
            if (elements.size == ItemService.LINK_CHECK_MAX) throw TooManyElementsException(p)
            elements += if (p.hasToken(JsonToken.VALUE_NULL)) null else ctxt.readValue(p, elementType)
        }
        return elements
    }
}

class CappedStringsDeserializer : CappedListDeserializer<String>(String::class.java)

class CappedBatchLinksDeserializer : CappedListDeserializer<ImportBatchLinkRequest>(ImportBatchLinkRequest::class.java)

/** 목록이 한도를 넘었다. 이름(`TooManyElements`)이 API 실패 로그 `fields`의 규칙이 된다. 메시지에 값을 넣지 않는다. */
class TooManyElementsException(p: JsonParser) :
    MismatchedInputException(p, "목록이 ${ItemService.LINK_CHECK_MAX}개를 넘는다", List::class.java)
