package com.depromeet.checkout.core.item.processing

import com.depromeet.checkout.core.common.error.AppException
import com.depromeet.checkout.core.common.error.causeName
import com.depromeet.checkout.core.common.error.withoutForeignMessages
import com.depromeet.checkout.core.image.ImageError
import com.depromeet.checkout.core.image.ImageFolder
import com.depromeet.checkout.core.image.ImageKey
import com.depromeet.checkout.core.image.ImageStorage
import com.depromeet.checkout.core.image.ImageUpload
import com.depromeet.checkout.core.item.SavedItem
import com.depromeet.checkout.core.item.SavedItemRepository
import com.depromeet.checkout.core.job.ProcessingJob
import com.depromeet.checkout.core.link.LinkContentFetcher
import org.slf4j.LoggerFactory

/**
 * 인스타그램 게시물의 대표 이미지를 우리 저장소에 복사한다. 원래 주소는 며칠 뒤 만료돼 저장해 둬도 열리지 않는다.
 * 외부 호출이라 트랜잭션 밖에서 부른다. 썸네일은 없어도 되는 값이라 실패해도 예외를 던지지 않고, 썸네일 없이 정리를 이어 가게 한다.
 */
internal class ThumbnailCopier(
    private val itemRepository: SavedItemRepository,
    private val fetcher: LinkContentFetcher,
    private val images: ImageStorage,
) {
    /**
     * 파일 이름을 저장물에 먼저 적고 올린다. 반대로 하면 올린 뒤 멈췄을 때 아무도 모르는 파일이 남는다.
     * 적어 둔 이름이 있으면 그 파일에 덮어쓴다. 다시 실행한 작업이 파일을 더 만들지 않는다.
     * [item] 은 작업을 시작할 때 읽은 저장물이다. 그때 이미 보이던 썸네일은 덮어쓰지 못해도 파일이 그대로 있어 지우지 않는다.
     */
    fun copy(job: ProcessingJob, item: SavedItem, imageUrl: String) {
        var key: ImageKey? = null
        try {
            val bytes = fetcher.fetchPostImage(imageUrl)
                ?: throw AppException(ImageError.IMAGE_UNSUPPORTED_TYPE, "인스타그램 이미지로 받을 수 없다")
            val file = ImageUpload.check(bytes)
            key = itemRepository.assignThumbnailKey(job.savedItemId, ImageKey.create(ImageFolder.THUMBNAIL)) ?: return
            images.upload(key, file)
            // 올리는 사이 저장물을 지웠으면, 지우는 쪽은 아직 없던 파일을 지우고 끝났을 수 있다.
            if (!isAlive(job)) discard(job, key)
        } catch (e: Exception) {
            val shown = item.shownThumbnailKey
            logFailure(
                if (shown == null) "썸네일을 복사하지 못해 썸네일 없이 정리한다" else "썸네일을 복사하지 못해 있던 썸네일을 그대로 둔다",
                job,
                e,
            )
            if (key != null && (key != shown || !isAlive(job))) discard(job, key)
        }
    }

    private fun isAlive(job: ProcessingJob): Boolean = itemRepository.findById(job.savedItemId)?.isAlive() == true

    /**
     * 파일을 지우고 이름을 비운다. 파일을 지우지 못했으면 저장물이 살아 있을 때만 비운다. 두면 열리지 않는 썸네일이 화면에 나온다.
     * 지운 저장물은 화면에 없으므로 이름을 남겨, 새벽 정리 작업([SavedItemRepository.findRemovableThumbnails])이 다시 지우게 한다.
     * 저장물을 지운 쪽이 올리기가 끝나기 전에 이름을 비웠을 수 있어 다시 적는다.
     */
    private fun discard(job: ProcessingJob, key: ImageKey) {
        try {
            images.delete(key)
        } catch (e: Exception) {
            logFailure("쓰지 않는 썸네일을 지우지 못했다", job, e)
            if (!isAlive(job)) {
                itemRepository.restoreRemovableThumbnailKey(job.savedItemId, key)
                return
            }
        }
        itemRepository.clearThumbnailKey(job.savedItemId)
    }

    private fun logFailure(what: String, job: ProcessingJob, e: Exception) {
        if (e is AppException) {
            log.warn(
                "{}: jobId={}, savedItemId={}, cause={}, detail={}",
                what,
                job.id,
                job.savedItemId,
                causeName(e),
                e.detail,
            )
        } else {
            log.error("{}: jobId={}, savedItemId={}", what, job.id, job.savedItemId, e.withoutForeignMessages())
        }
    }

    private companion object {
        val log = LoggerFactory.getLogger(ThumbnailCopier::class.java)
    }
}
