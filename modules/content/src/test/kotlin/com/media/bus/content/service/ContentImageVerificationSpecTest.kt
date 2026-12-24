package com.media.bus.content.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.content.dto.ImageUploadCommand
import com.media.bus.content.entity.enums.ImagePurpose
import com.media.bus.content.result.ContentResult
import com.media.bus.content.storage.ContentStorage
import com.media.bus.content.storage.PresignedUpload
import io.mockk.Called
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.time.OffsetDateTime

/** 이미지 키를 저장소에 묻기 전에 형식을 모두 확인하고, 발급한 키는 모두 받아들이는지 확인한다 */
@DisplayName("이미지 키 확인")
class ContentImageVerificationSpecTest {

    private val storage = mockk<ContentStorage>()
    private val service = ContentImageService(storage)

    @ParameterizedTest
    @ValueSource(
        strings = [
            "notice/0f8f5f0e-1111-4222-8333-944445555666.webp",
            "portfolio/0f8f5f0e-1111-4222-8333-944445555666.gif",
            "portfolio/not-a-uuid.webp",
            "portfolio/../0f8f5f0e-1111-4222-8333-944445555666.webp",
            "",
        ],
    )
    fun `키 하나라도 형식이 틀리면 위치와 상관없이 저장소를 부르지 않고 거절한다`(invalid: String) {
        every { storage.exists(any()) } returns true
        val orders = listOf(
            listOf(invalid, FIRST_KEY, SECOND_KEY),
            listOf(FIRST_KEY, invalid, SECOND_KEY),
            listOf(FIRST_KEY, SECOND_KEY, invalid),
        )

        orders.forEach { keys ->
            val ex = assertThrows<BusinessException> { service.verifyUploaded(ImagePurpose.PORTFOLIO, keys) }
            assertThat(ex.result).isEqualTo(ContentResult.INVALID_IMAGE_KEY)
            assertThat(ex.result.code).isEqualTo("W0007")
        }

        verify { storage wasNot Called }
    }

    @ParameterizedTest
    @CsvSource(
        "PORTFOLIO, image/webp, false",
        "PORTFOLIO, image/webp, true",
        "PORTFOLIO, image/jpeg, false",
        "PORTFOLIO, image/jpeg, true",
        "PORTFOLIO, image/png, false",
        "PORTFOLIO, image/png, true",
        "NOTICE, image/webp, false",
        "NOTICE, image/webp, true",
        "NOTICE, image/jpeg, false",
        "NOTICE, image/jpeg, true",
        "NOTICE, image/png, false",
        "NOTICE, image/png, true",
    )
    fun `업로드 URL로 발급한 키는 형식과 썸네일 여부에 상관없이 확인을 통과한다`(
        purpose: ImagePurpose,
        contentType: String,
        thumbnail: Boolean,
    ) {
        every { storage.maxUploadBytes } returns 10L * 1024 * 1024
        every { storage.presignUpload(any(), contentType, 2048) } returns
            PresignedUpload("https://upload.test/image", mapOf("Content-Type" to contentType), OffsetDateTime.now())
        every { storage.publicUrl(any()) } answers { "https://img.test/${firstArg<String>()}" }
        val key = service.issueUpload(ImageUploadCommand(purpose.name, contentType, 2048, thumbnail)).key
        every { storage.exists(key) } returns true

        assertThatCode { service.verifyUploaded(purpose, listOf(key)) }.doesNotThrowAnyException()

        verify { storage.exists(key) }
    }

    private companion object {

        const val FIRST_KEY = "portfolio/11111111-1111-4111-8111-111111111111.webp"
        const val SECOND_KEY = "portfolio/22222222-2222-4222-8222-222222222222_thumb.webp"
    }
}
