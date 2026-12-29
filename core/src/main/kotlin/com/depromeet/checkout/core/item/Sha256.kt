package com.depromeet.checkout.core.item

import java.security.MessageDigest

/** SHA-256 (16진수 64자). 같은 링크 · 같은 이미지를 가리는 데 쓴다. */
internal fun sha256(value: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(value).joinToString("") { "%02x".format(it) }
