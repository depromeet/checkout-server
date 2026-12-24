package com.depromeet.checkout.core.link

/** 링크에서 얼마나 받는지(scope.md "플랫폼별 수집 수준"). 플랫폼이 아니라 수집 경로로 정해서, 같은 플랫폼도 주소에 따라 다르다. */
enum class CollectLevel { AUTO, PARTIAL, LINK_MEMO }
