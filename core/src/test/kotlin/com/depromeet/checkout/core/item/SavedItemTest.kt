package com.depromeet.checkout.core.item

import com.depromeet.checkout.core.link.CollectLevel
import com.depromeet.checkout.core.link.Platform
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SavedItemTest {
    @Test
    fun `새 저장물은 처리 대기 상태이고 분석 결과가 비어 있다`() {
        val item = newItem()

        assertEquals(ProcessStatus.PENDING, item.processStatus)
        assertEquals(0, item.version)
        assertNull(item.category)
    }

    @Test
    fun `URL 해시가 16진수 64자가 아니면 만들 수 없다`() {
        assertFailsWith<IllegalArgumentException> { newItem(hash = "abc") }
    }

    @Test
    fun `메모가 200자를 넘으면 만들 수 없다`() {
        assertFailsWith<IllegalArgumentException> { newItem(memo = "가".repeat(201)) }
    }

    @Test
    fun `카테고리 없이 카테고리 출처만 있을 수 없다`() {
        assertFailsWith<IllegalArgumentException> { newItem().copy(categorySource = CategorySource.AI) }
    }

    @Test
    fun `제목이 500자를 넘는 분석 결과는 만들 수 없다`() {
        assertFailsWith<IllegalArgumentException> {
            AnalysisResult("가".repeat(501), null, Platform.OTHER, CollectLevel.AUTO, null, null, null, null, null)
        }
    }

    @Test
    fun `주제어가 50자를 넘으면 만들 수 없다`() {
        assertFailsWith<IllegalArgumentException> { SavedItemKeyword(1, "가".repeat(51), 0, NOW) }
    }

    @Test
    fun `임베딩 차원은 벡터 길이다`() {
        val embedding = SavedItemEmbedding(1, 1, floatArrayOf(1f, 2f), "model", 0, NOW)

        assertEquals(2, embedding.dimension)
    }

    @Test
    fun `정리 완료 · 정리 실패 저장물만 카테고리를 고를 수 있다`() {
        val choosable = ProcessStatus.entries.filter { newItem().copy(processStatus = it).canChooseCategory() }

        assertEquals(listOf(ProcessStatus.DONE, ProcessStatus.FAILED), choosable)
    }

    @Test
    fun `정리가 끝난 미분류 저장물만 재분류 대상이다`() {
        val reclassifiable = ProcessStatus.entries.filter { newItem().copy(processStatus = it).canReclassify() }

        assertEquals(listOf(ProcessStatus.DONE), reclassifiable)
    }

    @Test
    fun `AI 가 기타로 분류한 저장물은 재분류 대상이다`() {
        val item = savedItem(processStatus = ProcessStatus.DONE, category = Category.ETC)

        assertTrue(item.canReclassify())
    }

    @Test
    fun `직접 고른 카테고리나 AI 가 고른 기타가 아닌 카테고리가 있으면 재분류 대상이 아니다`() {
        val items = listOf(
            savedItem(
                processStatus = ProcessStatus.DONE,
                category = Category.ETC,
                categorySource = CategorySource.USER,
            ),
            savedItem(
                processStatus = ProcessStatus.DONE,
                category = Category.PLACE,
                categorySource = CategorySource.USER,
            ),
            savedItem(processStatus = ProcessStatus.DONE, category = Category.PLACE),
        )

        assertTrue(items.none { it.canReclassify() })
    }

    @Test
    fun `마지막 분류 뒤에 메모를 썼으면 메모를 고친 것이다`() {
        val item = savedItem(memo = "메모", memoWrittenAt = NOW.plusSeconds(1))

        assertTrue(item.memoWrittenAfter(NOW))
    }

    @Test
    fun `마지막 분류 전에 쓴 메모는 고친 것이 아니다`() {
        val item = savedItem(memo = "메모", memoWrittenAt = NOW)

        assertFalse(item.memoWrittenAfter(NOW))
        assertFalse(item.memoWrittenAfter(NOW.plusSeconds(1)))
    }

    @Test
    fun `분류 뒤에 메모를 지웠으면 고친 것이 아니다`() {
        val item = savedItem(memo = null, memoWrittenAt = NOW.plusSeconds(1))

        assertFalse(item.memoWrittenAfter(NOW))
    }

    @Test
    fun `분류한 적이 없으면 메모가 있을 때 고친 것으로 본다`() {
        assertTrue(savedItem(memo = "메모", memoWrittenAt = NOW).memoWrittenAfter(null))
        assertFalse(savedItem(memo = null, memoWrittenAt = NOW).memoWrittenAfter(null))
    }

    @Test
    fun `재분류 대상이고 마지막 분류 뒤에 메모를 고쳤으면 재분류를 요청할 수 있다`() {
        val item = savedItem(category = null, memo = "메모", memoWrittenAt = NOW.plusSeconds(1))

        assertTrue(item.canRequestReclassify(lastClassifiedAt = NOW))
        assertFalse(item.canRequestReclassify(lastClassifiedAt = NOW.plusSeconds(2)))
        assertFalse(item.copy(processStatus = ProcessStatus.FAILED).canRequestReclassify(lastClassifiedAt = NOW))
    }

    @Test
    fun `자동 분류 대상은 정리가 끝났거나 실패했고 직접 고르지 않은 미분류나 AI 기타다`() {
        val allowed = listOf(
            savedItem(processStatus = ProcessStatus.DONE, category = null),
            savedItem(processStatus = ProcessStatus.DONE, category = Category.ETC),
            savedItem(processStatus = ProcessStatus.FAILED, failCode = ItemFailReason.TEMPORARY, category = null),
        )
        val denied = listOf(
            savedItem(processStatus = ProcessStatus.PENDING, category = null),
            savedItem(processStatus = ProcessStatus.PROCESSING, category = null),
            savedItem(processStatus = ProcessStatus.DONE, category = Category.PLACE),
            savedItem(
                processStatus = ProcessStatus.DONE,
                category = Category.ETC,
                categorySource = CategorySource.USER,
            ),
        )

        assertTrue(allowed.all { it.isAutoClassifyTarget() })
        assertTrue(denied.none { it.isAutoClassifyTarget() })
    }

    @Test
    fun `직접 고르지 않은 정리 실패 저장물에 메모를 쓰면 메모 자동 분류를 시작한다`() {
        val failed = listOf(
            savedItem(processStatus = ProcessStatus.FAILED, failCode = ItemFailReason.ACCESS_DENIED, category = null),
            savedItem(
                processStatus = ProcessStatus.FAILED,
                failCode = ItemFailReason.TEMPORARY,
                category = Category.ETC,
            ),
        )

        assertTrue(failed.all { it.startsMemoClassify("메모") })
    }

    @Test
    fun `AI 가 기타가 아닌 카테고리를 고른 정리 실패 저장물도 메모를 고치면 메모 자동 분류를 시작한다`() {
        val item = savedItem(
            processStatus = ProcessStatus.FAILED,
            failCode = ItemFailReason.ACCESS_DENIED,
            category = Category.PLACE,
            categorySource = CategorySource.AI,
        )

        assertTrue(item.startsMemoClassify("고친 메모"))
        assertTrue(item.isAutoClassifyTarget())
    }

    @Test
    fun `직접 고른 카테고리가 있는 정리 실패 저장물은 자동 분류 대상이 아니다`() {
        val item = savedItem(
            processStatus = ProcessStatus.FAILED,
            failCode = ItemFailReason.TEMPORARY,
            category = Category.ETC,
            categorySource = CategorySource.USER,
        )

        assertFalse(item.isAutoClassifyTarget())
    }

    @Test
    fun `메모를 지웠거나 직접 고른 카테고리가 있거나 정리 실패가 아니면 메모 자동 분류를 시작하지 않는다`() {
        val failed =
            savedItem(processStatus = ProcessStatus.FAILED, failCode = ItemFailReason.TEMPORARY, category = null)
        val chosen = failed.copy(category = Category.PLACE, categorySource = CategorySource.USER)
        val done = savedItem(processStatus = ProcessStatus.DONE, category = null)

        assertFalse(failed.startsMemoClassify(null))
        assertFalse(chosen.startsMemoClassify("메모"))
        assertFalse(done.startsMemoClassify("메모"))
    }

    @Test
    fun `정리 완료 · 정리 실패 저장물만 메모를 쓸 수 있다`() {
        val editable = ProcessStatus.entries.filter { newItem().copy(processStatus = it).canEditMemo() }

        assertEquals(listOf(ProcessStatus.DONE, ProcessStatus.FAILED), editable)
    }

    @Test
    fun `가져온 곳은 한 번에 가져온 저장물에만 넣을 수 있다`() {
        val batch = newItem().copy(saveRoute = SaveRoute.BATCH, importSource = ImportSource.NOTION)

        assertEquals(ImportSource.NOTION, batch.importSource)
        assertFailsWith<IllegalArgumentException> { newItem().copy(importSource = ImportSource.NOTION) }
    }

    private fun newItem(hash: String = "0".repeat(64), memo: String? = null) = SavedItem.create(
        memberId = 1,
        originalUrl = "https://example.com",
        normalizedUrl = "https://example.com",
        normalizedUrlHash = hash,
        platform = Platform.OTHER,
        collectLevel = CollectLevel.LINK_MEMO,
        memo = memo,
        now = NOW,
    )

    @Test
    fun `정리 전 정리 중 저장물은 카테고리와 관계없이 가져오기 전체 목록에 남는다`() {
        val items = listOf(ProcessStatus.PENDING, ProcessStatus.PROCESSING).flatMap { status ->
            listOf(savedItem(processStatus = status, category = null), savedItem(processStatus = status))
        }

        assertTrue(items.all { it.isInImportList(ImportFilter.ALL) })
    }

    @Test
    fun `카테고리가 없는 정리 실패 저장물은 가져오기 전체 목록에 남는다`() {
        val failed =
            savedItem(processStatus = ProcessStatus.FAILED, failCode = ItemFailReason.TEMPORARY, category = null)

        assertTrue(failed.isInImportList(ImportFilter.ALL))
    }

    @Test
    fun `카테고리가 생긴 정리 실패 저장물은 가져오기 두 목록에서 빠진다`() {
        val chosen = savedItem(
            processStatus = ProcessStatus.FAILED,
            failCode = ItemFailReason.TEMPORARY,
            categorySource = CategorySource.USER,
        )
        val classifiedByMemo = savedItem(
            processStatus = ProcessStatus.FAILED,
            failCode = ItemFailReason.ACCESS_DENIED,
            category = Category.ETC,
        )

        for (item in listOf(chosen, classifiedByMemo)) {
            assertFalse(item.isInImportList(ImportFilter.ALL))
            assertFalse(item.isInImportList(ImportFilter.UNCLASSIFIED))
        }
    }

    @Test
    fun `컬렉션에는 정리 완료 저장물과 카테고리가 있는 정리 실패 저장물이 들어간다`() {
        val included = listOf(
            savedItem(processStatus = ProcessStatus.DONE, category = null),
            savedItem(processStatus = ProcessStatus.DONE),
            savedItem(
                processStatus = ProcessStatus.FAILED,
                failCode = ItemFailReason.TEMPORARY,
                category = Category.ETC,
            ),
        )

        assertTrue(included.all { it.isInCollection() })
    }

    @Test
    fun `정리 전 · 정리 중 저장물과 카테고리가 없는 정리 실패 저장물은 컬렉션에 들어가지 않는다`() {
        val excluded = listOf(
            savedItem(processStatus = ProcessStatus.PENDING),
            savedItem(processStatus = ProcessStatus.PROCESSING),
            savedItem(processStatus = ProcessStatus.FAILED, failCode = ItemFailReason.TEMPORARY, category = null),
        )

        assertTrue(excluded.none { it.isInCollection() })
    }

    @Test
    fun `정리가 끝난 미분류 저장물은 가져오기 전체 목록에 남는다`() {
        val unclassified = savedItem(processStatus = ProcessStatus.DONE, category = null)

        assertTrue(unclassified.isInImportList(ImportFilter.ALL))
    }

    @Test
    fun `정리가 끝난 뒤 카테고리가 생기면 가져오기 두 목록에서 빠진다`() {
        val classifiedByAi = savedItem(processStatus = ProcessStatus.DONE, categorySource = CategorySource.AI)
        val chosenOnUnclassified = savedItem(processStatus = ProcessStatus.DONE, categorySource = CategorySource.USER)

        for (item in listOf(classifiedByAi, chosenOnUnclassified)) {
            assertFalse(item.isInImportList(ImportFilter.ALL))
            assertFalse(item.isInImportList(ImportFilter.UNCLASSIFIED))
        }
    }

    @Test
    fun `가져오기 미분류 목록은 정리가 끝났고 카테고리가 없는 저장물만이다`() {
        val unclassified = savedItem(processStatus = ProcessStatus.DONE, category = null)
        val others = listOf(
            savedItem(processStatus = ProcessStatus.PENDING, category = null),
            savedItem(processStatus = ProcessStatus.PROCESSING, category = null),
            savedItem(processStatus = ProcessStatus.FAILED, failCode = ItemFailReason.TEMPORARY, category = null),
        )

        assertTrue(unclassified.isInImportList(ImportFilter.UNCLASSIFIED))
        assertTrue(others.none { it.isInImportList(ImportFilter.UNCLASSIFIED) })
    }

    @Test
    fun `정리에 실패하면 메모가 있고 카테고리가 없거나 AI 가 고른 기타일 때만 메모로 자동 분류한다`() {
        fun item(category: Category?, source: CategorySource?, memo: String? = "메모") = savedItem(
            processStatus = ProcessStatus.FAILED,
            category = category,
            categorySource = source,
            memo = memo,
        )

        assertTrue(item(null, null).classifiesMemoOnFailure())
        assertTrue(item(Category.ETC, CategorySource.AI).classifiesMemoOnFailure())
        assertFalse(item(Category.ETC, CategorySource.USER).classifiesMemoOnFailure())
        assertFalse(item(Category.PLACE, CategorySource.AI).classifiesMemoOnFailure())
        assertFalse(item(Category.ETC, CategorySource.AI, memo = null).classifiesMemoOnFailure())
    }

    @Test
    fun `카테고리가 있는 정리 실패 저장물은 다시 정리하는 동안 정리 실패 그대로 컬렉션에 남는다`() {
        val chosen = savedItem(processStatus = ProcessStatus.FAILED, categorySource = CategorySource.USER)
        val byMemo = savedItem(processStatus = ProcessStatus.FAILED, categorySource = CategorySource.AI)
        val etc = savedItem(processStatus = ProcessStatus.FAILED, category = Category.ETC)

        assertTrue(listOf(chosen, byMemo, etc).all { it.keepsCollectionOnRetry() })
    }

    @Test
    fun `카테고리가 없는 정리 실패 저장물과 정리 실패가 아닌 저장물은 다시 정리할 때 컬렉션에 남지 않는다`() {
        val others = listOf(
            savedItem(processStatus = ProcessStatus.FAILED, failCode = ItemFailReason.TEMPORARY, category = null),
            savedItem(processStatus = ProcessStatus.PENDING, category = null),
            savedItem(processStatus = ProcessStatus.PROCESSING, category = null),
            savedItem(processStatus = ProcessStatus.DONE),
        )

        assertTrue(others.none { it.keepsCollectionOnRetry() })
    }

    @Test
    fun `일시적 오류나 정리 한도로 정리에 실패한 저장물은 정리하지 못한 묶음에 들고 원문 접근 제한은 들지 않는다`() {
        fun group(failCode: ItemFailReason?) = savedItem(
            processStatus = ProcessStatus.FAILED,
            failCode = failCode,
            category = Category.ETC,
        ).attentionGroup()

        assertEquals(AttentionGroup.RETRY, group(ItemFailReason.TEMPORARY))
        assertEquals(AttentionGroup.RETRY, group(ItemFailReason.DAILY_LIMIT))
        assertEquals(AttentionGroup.RETRY, group(failCode = null))
        assertNull(group(ItemFailReason.ACCESS_DENIED))
    }

    @Test
    fun `링크만 저장된 저장물은 메모가 필요한 묶음에 들고 내용을 받아 오지 않는 링크와 이미지는 들지 않는다`() {
        val linkOnly = savedItem(collectLevel = CollectLevel.LINK_MEMO, category = null)
        val notFetched = savedItem(collectLevel = CollectLevel.AUTO, title = null, category = null)
        val image = savedItem(imageId = UUID.randomUUID(), category = null)

        assertEquals(AttentionGroup.MEMO, linkOnly.attentionGroup())
        assertNull(notFetched.attentionGroup())
        assertNull(image.attentionGroup())
    }

    @Test
    fun `메모가 있거나 카테고리를 직접 골랐거나 정리가 끝나지 않은 저장물은 확인이 필요한 정보가 아니다`() {
        val failed = savedItem(processStatus = ProcessStatus.FAILED, failCode = ItemFailReason.TEMPORARY)
        val linkOnly = savedItem(collectLevel = CollectLevel.LINK_MEMO)

        for (item in listOf(failed, linkOnly)) {
            assertNotNull(item.attentionGroup())
            assertNull(item.copy(memo = "메모").attentionGroup())
            assertNull(item.copy(categorySource = CategorySource.USER).attentionGroup())
            for (status in SavedItem.BEING_PROCESSED) {
                assertNull(item.copy(processStatus = status, failCode = null).attentionGroup())
            }
        }
    }

    companion object {
        private val NOW = Instant.parse("2026-11-21T03:00:00Z")
    }
}
