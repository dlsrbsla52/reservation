package com.media.bus.content.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.content.dto.ContentImageView
import com.media.bus.content.dto.NoticeCommand
import com.media.bus.content.dto.NoticeView
import com.media.bus.content.entity.NoticeEntity
import com.media.bus.content.entity.NoticeImageEntity
import com.media.bus.content.repository.ContentImageRepository
import com.media.bus.content.repository.NoticeRepository
import com.media.bus.content.result.ContentResult
import com.media.bus.content.storage.ContentStorage
import com.media.bus.content.support.flushImageKeys
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.util.*

/** 공지사항 쓰기 트랜잭션 경계. 저장소 확인 같은 외부 호출은 이 클래스를 부르기 전에 끝낸다. */
@Component
class NoticeWriter(
    private val noticeRepository: NoticeRepository,
    private val contentImageRepository: ContentImageRepository,
    private val storage: ContentStorage,
) {

    @Transactional(readOnly = true)
    fun findByLegacyIdx(legacyIdx: Int): NoticeView? =
        noticeRepository.findByLegacyIdx(legacyIdx)?.let { noticeRepository.viewOf(it, storage) }

    /** 지금 연결된 이미지 키. 공지가 없으면 404. */
    @Transactional(readOnly = true)
    fun currentImageKeys(id: UUID): Set<String> {
        if (noticeRepository.findById(id) == null) throw BusinessException(ContentResult.NOTICE_NOT_FOUND)

        return imageKeys(id).toSet()
    }

    @Transactional
    fun insert(command: NoticeCommand, keys: List<String>): NoticeView {
        requireKeysFree(keys, null)
        val entity = NoticeEntity.create(command)
        entity.flush()
        saveImages(entity.id.value, keys)

        return noticeRepository.viewOf(entity, storage)
    }

    /** 내용과 이미지 목록을 바꾸고 빠진 이미지는 커밋 후 지운다. 새 키는 지금 이 공지가 쓰거나 [verified](업로드를 확인한 키)에 있어야 한다. */
    @Transactional
    fun update(
        id: UUID,
        command: NoticeCommand,
        keys: List<String>,
        verified: Set<String>,
    ): NoticeView {
        val entity = lock(id)
        val previous = imageKeys(id)
        if (!(verified + previous).containsAll(keys)) throw BusinessException(ContentResult.CONTENT_CHANGED)

        requireKeysFree(keys, id)
        entity.update(command)
        noticeRepository.deleteImages(id)
        saveImages(id, keys)
        storage.deleteAfterCommit(previous - keys.toSet())

        return noticeRepository.viewOf(entity, storage)
    }

    /** 공지와 이미지 행을 지우고 이미지를 커밋 후 삭제 대상으로 넘긴다. */
    @Transactional
    fun delete(id: UUID) {
        val entity = lock(id)
        val keys = imageKeys(id)
        noticeRepository.deleteImages(id)
        entity.delete()
        storage.deleteAfterCommit(keys)
    }

    /** 받은 순서를 정렬 순서로 저장한다. 같은 이미지를 동시에 저장하는 요청끼리 교착이 나지 않게 행은 키 순서로 넣는다. */
    private fun saveImages(noticeId: UUID, keys: List<String>) {
        keys.withIndex().sortedBy { it.value }.forEach { (index, key) -> NoticeImageEntity.create(noticeId, key, index) }
        flushImageKeys()
    }

    private fun requireKeysFree(keys: List<String>, exceptId: UUID?) {
        if (contentImageRepository.isInUse(keys, exceptNoticeId = exceptId)) throw BusinessException(ContentResult.IMAGE_KEY_IN_USE)
    }

    private fun imageKeys(id: UUID): List<String> = noticeRepository.findImages(id).map { it.imageKey }

    private fun lock(id: UUID): NoticeEntity =
        noticeRepository.lockById(id) ?: throw BusinessException(ContentResult.NOTICE_NOT_FOUND)
}

/** 공지의 이미지를 순서대로 읽어 상세 조회 모델로 만든다. */
internal fun NoticeRepository.viewOf(entity: NoticeEntity, storage: ContentStorage) = NoticeView(
    id = entity.id.value,
    title = entity.title,
    body = entity.body,
    pinned = entity.pinned,
    visible = entity.visible,
    viewCount = entity.viewCount,
    publishedAt = entity.publishedAt,
    images = findImages(entity.id.value).map { ContentImageView(it.imageKey, storage.publicUrl(it.imageKey)) },
    legacyIdx = entity.legacyIdx,
    createdAt = entity.createdAt,
    updatedAt = entity.updatedAt,
)
