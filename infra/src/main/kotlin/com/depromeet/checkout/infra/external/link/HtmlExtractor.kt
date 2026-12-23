package com.depromeet.checkout.infra.external.link

import org.jsoup.nodes.Document
import tools.jackson.core.JacksonException
import tools.jackson.core.json.JsonReadFeature
import tools.jackson.databind.DeserializationFeature
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

/**
 * Content-Type 이 HTML(`text/html`, `application/xhtml+xml`)이거나 없는지. 없으면 브라우저처럼 HTML 로 읽어 본다.
 * charset 등 매개변수는 보지 않는다(모르는 charset 이어도 HTML 이다).
 */
internal fun String?.isHtmlOrUnknown(): Boolean =
    isNullOrBlank() || substringBefore(';').trim().lowercase() in HTML_MEDIA_TYPES

private val HTML_MEDIA_TYPES = setOf("text/html", "application/xhtml+xml")

/** 본문 글자. 본문이 아닌 영역(#47 방식)을 빼고 남은 글자를 공백 하나로 이어 붙인다. */
internal fun Document.bodyText(): String? {
    val body = body().clone()
    body.select(NON_CONTENT_TAGS).remove()
    return body.text().ifBlank { null }
}

private const val NON_CONTENT_TAGS = "script, style, noscript, svg, nav, footer, header, form"

/**
 * 페이지가 JSON-LD 최상위 타입(`@graph` 항목 포함)으로 블로그 글이나 블로그(`BlogPosting`, `Blog`)라고 밝혔는지.
 * 안쪽 객체(작성자 등)의 타입은 보지 않는다. RSS·generator·og:type 은 뉴스에도 있어 쓰지 않는다.
 */
internal fun Document.declaresBlog(): Boolean = select("script[type=application/ld+json]").any { script ->
    jsonLdTopLevelTypes(script.data()).any { it in BLOG_JSON_LD_TYPES }
}

/** JSON-LD 최상위 항목들의 `@type` 이름. `http://schema.org/BlogPosting` 같은 전체 주소는 끝의 이름만 쓴다. 읽지 못하면 비어 있다. */
private fun jsonLdTopLevelTypes(json: String): List<String> {
    val root = try {
        LENIENT_JSON.readTree(json.withoutHtmlWrapper())
    } catch (_: JacksonException) {
        return emptyList()
    }
    val items = root.asNodes()
    return (items + items.flatMap { it.path("@graph").asNodes() })
        .flatMap { it.path("@type").asNodes() }
        .filter { it.isString }
        .map { it.stringValue().substringAfterLast('/').substringAfterLast(':') }
}

/** 배열이면 그 항목들, 값이 없으면 빈 목록, 그 밖에는 자기 하나다. JSON-LD 는 항목이 하나면 배열 없이 쓸 수 있다. */
private fun JsonNode.asNodes(): List<JsonNode> = when {
    isArray -> toList()
    isMissingNode || isNull -> emptyList()
    else -> listOf(this)
}

/** 앞뒤의 HTML 주석 표시(`<!--`, `-->`)를 떼고, CDATA 표시(`<![CDATA[`, `]]>`)는 어디에 있든 지운다. 그 표시를 감싼 `/* */` 는 주석 허용으로 읽는다. */
private fun String.withoutHtmlWrapper(): String =
    trim().removePrefix("<!--").removeSuffix("-->").replace("<![CDATA[", "").replace("]]>", "")

/** 실제 페이지의 JSON-LD 는 엄격한 JSON 이 아닐 때가 많다. 문자열 안 줄바꿈, 끝의 쉼표, 주석을 받아 주고, 첫 값 뒤에 남은 글자(`;` 등)는 읽지 않는다. */
private val LENIENT_JSON: JsonMapper = JsonMapper.builder()
    .enable(
        JsonReadFeature.ALLOW_UNESCAPED_CONTROL_CHARS,
        JsonReadFeature.ALLOW_TRAILING_COMMA,
        JsonReadFeature.ALLOW_JAVA_COMMENTS,
    )
    .disable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
    .build()

private val BLOG_JSON_LD_TYPES = setOf("BlogPosting", "Blog")

/** `<meta {attribute}="{value}" content="…">` 의 content. 없거나 비어 있으면 null 이다. */
internal fun Document.meta(attribute: String, value: String): String? =
    selectFirst("meta[$attribute=$value]")?.attr("content")?.ifBlank { null }
