package com.depromeet.checkout.infra.external.link

import org.jsoup.nodes.Document

/**
 * 인스타그램 게시물 페이지에서 읽은 값. 로그인 없이 열면 본문 없이 미리보기 값(og)만 온다.
 * 아이디 · 좋아요 수가 든 미리보기 설명은 외부 AI 로 보내지 않게 글만 뽑고 버린다.
 */
internal class InstagramPostPage(
    /** 글을 뗀 미리보기 제목("OO on Instagram"). OO 는 계정 이름이다. 이 모양이 아니면 null 이다. */
    val title: String?,
    /** 게시물 글. 없거나 이모지 · 해시태그 · @태그뿐이면 null 이다. */
    val text: String?,
    val imageUrl: String?,
) {
    companion object {
        /** 미리보기 값이 없으면 null 이다. 비공개 · 지워짐 · 막힘이면 오류가 아니라 이런 200 응답이 온다. */
        fun of(document: Document): InstagramPostPage? {
            val title = document.meta("property", "og:title")?.replace(DIRECTION_MARKS, "")
            val description = document.meta("property", "og:description")?.replace(DIRECTION_MARKS, "")
            if (title == null && description == null) return null
            val text = description?.let { CAPTION_IN_DESCRIPTION.find(it) } ?: title?.let { CAPTION_IN_TITLE.find(it) }
            return InstagramPostPage(
                title = title?.substringBefore(TITLE_SUFFIX, "")?.trim()?.ifEmpty { null }?.let { it + TITLE_SUFFIX },
                text = text?.groupValues?.get(1)?.trim()?.takeIf { it.hasWords() },
                imageUrl = document.selectFirst("meta[property=og:image]")?.absUrl("content")?.ifBlank { null },
            )
        }

        /** 해시태그 · @태그를 뺀 뒤 글자가 남는지. */
        private fun String.hasWords(): Boolean = replace(TAGS, "").any { it.isLetter() }

        private const val TITLE_SUFFIX = " on Instagram"

        /** `… likes, … comments - 아이디 on May 12, 2026: "글". ` */
        private val CAPTION_IN_DESCRIPTION =
            Regex(""" on [A-Z][a-z]+ \d{1,2}, \d{4}: "(.*)"\.?\s*$""", RegexOption.DOT_MATCHES_ALL)

        /** `OO on Instagram: "글"` */
        private val CAPTION_IN_TITLE = Regex(""" on Instagram: "(.*)"\s*$""", RegexOption.DOT_MATCHES_ALL)

        /** 띄어 쓰지 않고 이어 붙인 태그(`#맛집#카페`)도 한 번에 지운다. 글자 바로 뒤의 @ 는 이메일일 수 있어 태그로 보지 않는다. */
        private val TAGS =
            Regex("""(?:#|(?<![\p{L}\p{N}_])@)[\p{L}\p{M}\p{N}_.]+(?:[#@][\p{L}\p{M}\p{N}_.]+)*""")

        /** 글자 방향을 정하는 보이지 않는 문자. 인스타그램이 `on Instagram` 이나 날짜 뒤에 넣기도 한다. */
        private val DIRECTION_MARKS = Regex("[\u200E\u200F\u202A-\u202E\u2066-\u2069]")
    }
}
