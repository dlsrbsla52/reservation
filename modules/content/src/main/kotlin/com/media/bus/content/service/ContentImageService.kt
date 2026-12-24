package com.media.bus.content.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.validation.InputValidator
import com.media.bus.content.dto.ImageUploadCommand
import com.media.bus.content.dto.ImageUploadTicket
import com.media.bus.content.entity.enums.ImagePurpose
import com.media.bus.content.result.ContentResult
import com.media.bus.content.storage.ContentStorage
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.util.*

/** 콘텐츠 이미지 업로드 URL 발급과 등록 전 키 검증 */
@Service
class ContentImageService(
    private val storage: ContentStorage,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** 용도·형식·크기를 검증하고 새 객체 키로 업로드 URL을 발급한다. */
    fun issueUpload(command: ImageUploadCommand): ImageUploadTicket {
        InputValidator.validate(command)
        val purpose = ImagePurpose.fromName(command.purpose) ?: throw BusinessException(ContentResult.INVALID_CATEGORY)
        val extension = EXTENSIONS[command.contentType] ?: throw BusinessException(ContentResult.UNSUPPORTED_IMAGE_TYPE)
        if (command.contentLength > storage.maxUploadBytes) throw BusinessException(ContentResult.IMAGE_TOO_LARGE)

        val suffix = if (command.thumbnail) "_thumb" else ""
        val key = "${purpose.prefix()}/${UUID.randomUUID()}$suffix.$extension"
        val presigned = storage.presignUpload(key, command.contentType, command.contentLength)
        log.info("[ContentImageService] 이미지 업로드 URL 발급: purpose={}, key={}", purpose, key)

        return ImageUploadTicket(
            key = key,
            uploadUrl = presigned.url,
            headers = presigned.headers,
            publicUrl = storage.publicUrl(key),
            expiresAt = presigned.expiresAt,
        )
    }

    /** 모든 키가 이 서비스가 발급한 형식인지 먼저 보고, 실제로 업로드된 객체인지 확인한다. */
    fun verifyUploaded(purpose: ImagePurpose, keys: Collection<String>) {
        val pattern = keyPattern(purpose)
        if (!keys.all(pattern::matches)) throw BusinessException(ContentResult.INVALID_IMAGE_KEY)
        if (!keys.all(storage::exists)) throw BusinessException(ContentResult.IMAGE_NOT_UPLOADED)
    }

    companion object {

        private val EXTENSIONS = mapOf("image/webp" to "webp", "image/jpeg" to "jpg", "image/png" to "png")

        private fun ImagePurpose.prefix() = name.lowercase(Locale.ROOT)

        internal fun keyPattern(purpose: ImagePurpose) = Regex(
            "^${purpose.prefix()}/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}(_thumb)?" +
                "\\.(${EXTENSIONS.values.joinToString("|")})$",
        )
    }
}
