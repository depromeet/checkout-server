package com.depromeet.checkout.api.web.item

import com.depromeet.checkout.core.item.ItemService
import tools.jackson.core.JsonParser
import tools.jackson.core.JsonToken
import tools.jackson.databind.DeserializationContext
import tools.jackson.databind.deser.std.StdDeserializer
import tools.jackson.databind.exc.MismatchedInputException

/**
 * 확인할 링크 목록(I-6)을 하나씩 읽다가 한도([ItemService.LINK_CHECK_MAX])를 넘으면 나머지를 읽지 않고 거절한다.
 * 다 읽고 나서 세면 짧은 글자로 채운 본문이 수십만 개의 객체가 되어 앱 메모리가 바닥난다.
 *
 * 원소는 앱의 문자열 역직렬화기로 읽어 NUL 문자 거절도 그대로 걸린다.
 */
class LinkUrlsDeserializer : StdDeserializer<List<String?>>(List::class.java) {
    override fun deserialize(p: JsonParser, ctxt: DeserializationContext): List<String?> {
        if (!p.isExpectedStartArrayToken) throw ctxt.wrongTokenException(p, handledType(), JsonToken.START_ARRAY, null)
        val urls = mutableListOf<String?>()
        while (p.nextToken() != JsonToken.END_ARRAY) {
            if (urls.size == ItemService.LINK_CHECK_MAX) throw TooManyLinksException(p)
            urls += if (p.hasToken(JsonToken.VALUE_NULL)) null else ctxt.readValue(p, String::class.java)
        }
        return urls
    }
}

/** 확인할 링크가 한도를 넘었다. 이름(`TooManyLinks`)이 API 실패 로그 `fields`의 규칙이 된다. 메시지에 값을 넣지 않는다. */
class TooManyLinksException(p: JsonParser) :
    MismatchedInputException(p, "링크가 ${ItemService.LINK_CHECK_MAX}개를 넘는다", List::class.java)
