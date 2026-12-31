package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.common.error.AppException

/** 링크 저장(I-1) 요청의 입력값. 이미 담은 링크 확인(I-6)도 링크를 같은 기준으로 뽑는다. 길이는 Kotlin `String.length`(JS `length` 와 같다)로 센다. */
object SaveInput {
    const val URL_MAX = 2048

    /** 링크로 보는 것은 `http://` · `https://` 로 시작하는 주소다. 공백 전까지를 주소로 본다. */
    private val LINK = Regex("""(?i)https?://\S+""")

    /** 글이 섞여 있으면 링크 부분만 뽑고, 여러 개면 첫 번째를 쓴다. */
    fun extractUrl(text: String?): String {
        val url = text?.let { LINK.find(it)?.value }
            ?: throw AppException(ItemError.ITEM_INVALID_URL, "링크가 없다")
        if (url.length > URL_MAX) throw AppException(ItemError.ITEM_URL_TOO_LONG, "length=${url.length}")
        return url
    }

    /**
     * 앞뒤 공백을 뺀 메모. 비었거나 공백만이면 메모 없음(null)이다.
     * 메모 쓰기(S-6)도 같은 셈법이다(spec `be/api-collection.md` S-6). 공백은 웹과 같게 JS `trim()` 이 지우는 문자다([isJsTrimSpace]).
     */
    fun memo(raw: String?): String? {
        val memo = raw?.trim { it.isJsTrimSpace() }?.ifEmpty { null } ?: return null
        if (memo.length > SavedItem.MEMO_MAX) throw AppException(ItemError.ITEM_MEMO_TOO_LONG, "length=${memo.length}")
        return memo
    }

    /**
     * JS `trim()` 이 지우는 문자(ECMAScript WhiteSpace · LineTerminator): 탭, 세로 탭, 폼 피드, 줄 바꿈, BOM(U+FEFF),
     * U+2028 · U+2029, 공백 구분자(Zs, 일반 공백 · U+00A0 · U+3000 등). Kotlin `trim()` 과 달리 BOM 을 지우고 U+001C ~ U+001F 는 남긴다.
     */
    private fun Char.isJsTrimSpace(): Boolean = when (this) {
        '\t', '\u000B', '\u000C', '\n', '\r', '\uFEFF', '\u2028', '\u2029' -> true
        else -> Character.getType(this) == Character.SPACE_SEPARATOR.toInt()
    }
}
