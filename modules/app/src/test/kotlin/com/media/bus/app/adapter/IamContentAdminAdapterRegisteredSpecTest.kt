package com.media.bus.app.adapter

import com.media.bus.content.dto.NoticeView
import com.media.bus.content.dto.PortfolioView
import com.media.bus.content.dto.Registered
import com.media.bus.content.entity.enums.PortfolioCategory
import com.media.bus.content.service.ContentImageService
import com.media.bus.content.service.FaqService
import com.media.bus.content.service.InquiryService
import com.media.bus.content.service.NoticeService
import com.media.bus.content.service.PortfolioService
import com.media.bus.iam.port.dto.content.AdminNoticeRequest
import com.media.bus.iam.port.dto.content.AdminPortfolioRequest
import io.mockk.every
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.time.OffsetDateTime
import java.util.*

/** 콘텐츠 등록이 새로 만든 것인지를 어댑터가 그대로 옮기는지 고정한다 */
@DisplayName("IamContentAdminAdapter 등록 결과의 신규 여부")
class IamContentAdminAdapterRegisteredSpecTest {

    private val portfolioService = mockk<PortfolioService>()
    private val noticeService = mockk<NoticeService>()
    private val adapter = IamContentAdminAdapter(
        mockk<ContentImageService>(),
        portfolioService,
        noticeService,
        mockk<FaqService>(),
        mockk<InquiryService>(),
    )
    private val id = UUID.randomUUID()
    private val now = OffsetDateTime.parse("2026-11-25T10:00:00+09:00")

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `포트폴리오 등록 결과의 신규 여부와 항목을 그대로 옮긴다`(created: Boolean) {
        val view = PortfolioView(
            id = id,
            title = "더미 항목",
            category = PortfolioCategory.ETC,
            description = null,
            imageKey = "portfolio/a.webp",
            thumbnailKey = "portfolio/a_thumb.webp",
            imageUrl = "https://img.test/a.webp",
            thumbnailUrl = "https://img.test/a_thumb.webp",
            sortOrder = 1,
            visible = true,
            legacyIdx = 7,
            createdAt = now,
            updatedAt = now,
        )
        every { portfolioService.register(any()) } returns Registered(view, created)

        val result = adapter.createPortfolio(
            AdminPortfolioRequest(title = "더미 항목", category = "ETC", imageKey = view.imageKey, thumbnailKey = view.thumbnailKey),
        )

        assertThat(result.created).isEqualTo(created)
        assertThat(result.item.id).isEqualTo(id)
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `공지 등록 결과의 신규 여부와 글을 그대로 옮긴다`(created: Boolean) {
        val view = NoticeView(
            id = id,
            title = "더미 제목",
            body = "더미 본문",
            pinned = false,
            visible = true,
            viewCount = 0,
            publishedAt = now,
            images = emptyList(),
            legacyIdx = 7,
            createdAt = now,
            updatedAt = now,
        )
        every { noticeService.register(any()) } returns Registered(view, created)

        val result = adapter.createNotice(AdminNoticeRequest(title = "더미 제목", body = "더미 본문"))

        assertThat(result.created).isEqualTo(created)
        assertThat(result.item.id).isEqualTo(id)
    }
}
