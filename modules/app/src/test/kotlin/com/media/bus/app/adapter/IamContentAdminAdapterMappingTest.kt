package com.media.bus.app.adapter

import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.content.dto.ContentImageView
import com.media.bus.content.dto.FaqCommand
import com.media.bus.content.dto.FaqView
import com.media.bus.content.dto.ImageUploadCommand
import com.media.bus.content.dto.ImageUploadTicket
import com.media.bus.content.dto.InquiryView
import com.media.bus.content.dto.NoticeSummaryView
import com.media.bus.content.dto.NoticeView
import com.media.bus.content.dto.PortfolioView
import com.media.bus.content.entity.enums.FaqCategory
import com.media.bus.content.entity.enums.InquiryStatus
import com.media.bus.content.entity.enums.PortfolioCategory
import com.media.bus.content.service.ContentImageService
import com.media.bus.content.service.FaqService
import com.media.bus.content.service.InquiryService
import com.media.bus.content.service.NoticeService
import com.media.bus.content.service.PortfolioService
import com.media.bus.iam.port.dto.content.AdminFaq
import com.media.bus.iam.port.dto.content.AdminFaqRequest
import com.media.bus.iam.port.dto.content.AdminImageUploadRequest
import com.media.bus.iam.port.dto.content.AdminImageUploadTicket
import com.media.bus.iam.port.dto.content.AdminInquiry
import com.media.bus.iam.port.dto.content.AdminNotice
import com.media.bus.iam.port.dto.content.AdminNoticeImage
import com.media.bus.iam.port.dto.content.AdminNoticeSummary
import com.media.bus.iam.port.dto.content.AdminPortfolio
import io.mockk.every
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.OffsetDateTime
import java.util.*

/** iam → content 어댑터가 DTO 필드를 빠짐없이 제자리에 옮기는지 고정한다 */
@DisplayName("IamContentAdminAdapter 필드 변환")
class IamContentAdminAdapterMappingTest {

    private val contentImageService = mockk<ContentImageService>()
    private val portfolioService = mockk<PortfolioService>()
    private val noticeService = mockk<NoticeService>()
    private val faqService = mockk<FaqService>()
    private val inquiryService = mockk<InquiryService>()
    private val adapter = IamContentAdminAdapter(contentImageService, portfolioService, noticeService, faqService, inquiryService)

    private val id = UUID.randomUUID()
    private val firstTime = OffsetDateTime.parse("2026-11-25T10:00:00+09:00")
    private val secondTime = OffsetDateTime.parse("2026-11-26T11:00:00+09:00")
    private val thirdTime = OffsetDateTime.parse("2026-11-27T12:00:00+09:00")

    @Test
    fun `포트폴리오 응답은 모든 필드를 제자리에 옮긴다`() {
        every { portfolioService.get(id) } returns PortfolioView(
            id = id,
            title = "오목교역",
            category = PortfolioCategory.FNB,
            description = "설명",
            imageKey = "portfolio/original.webp",
            thumbnailKey = "portfolio/small_thumb.webp",
            imageUrl = "https://img.test/original.webp",
            thumbnailUrl = "https://img.test/small_thumb.webp",
            sortOrder = 3,
            visible = false,
            legacyIdx = 118,
            createdAt = firstTime,
            updatedAt = secondTime,
        )

        assertThat(adapter.getPortfolio(id)).isEqualTo(
            AdminPortfolio(
                id = id,
                title = "오목교역",
                category = "FNB",
                description = "설명",
                imageKey = "portfolio/original.webp",
                thumbnailKey = "portfolio/small_thumb.webp",
                imageUrl = "https://img.test/original.webp",
                thumbnailUrl = "https://img.test/small_thumb.webp",
                sortOrder = 3,
                visible = false,
                legacyIdx = 118,
                createdAt = firstTime,
                updatedAt = secondTime,
            ),
        )
    }

    @Test
    fun `FAQ 등록과 수정은 요청의 모든 필드를 넘기고 응답의 모든 필드를 옮긴다`() {
        val request = AdminFaqRequest(category = "HOSPITAL", question = "질문", answer = "답변", visible = false)
        val command = FaqCommand(category = "HOSPITAL", question = "질문", answer = "답변", visible = false)
        every { faqService.create(command) } returns faqView()
        every { faqService.update(id, command) } returns faqView()

        assertThat(adapter.createFaq(request)).isEqualTo(adminFaq())
        assertThat(adapter.updateFaq(id, request)).isEqualTo(adminFaq())
    }

    @Test
    fun `FAQ 노출 여부를 생략하면 노출로 채운다`() {
        val request = AdminFaqRequest(category = "HOSPITAL", question = "질문", answer = "답변")
        val command = FaqCommand(category = "HOSPITAL", question = "질문", answer = "답변", visible = true)
        every { faqService.create(command) } returns faqView()
        every { faqService.update(id, command) } returns faqView()

        assertThat(adapter.createFaq(request)).isEqualTo(adminFaq())
        assertThat(adapter.updateFaq(id, request)).isEqualTo(adminFaq())
    }

    @Test
    fun `FAQ 목록은 순서대로 모든 필드를 옮긴다`() {
        val otherId = UUID.randomUUID()
        every { faqService.getAdminList() } returns listOf(
            faqView(),
            faqView().copy(id = otherId, category = FaqCategory.MEDIA, visible = true),
        )

        assertThat(adapter.getFaqs()).containsExactly(
            adminFaq(),
            adminFaq().copy(id = otherId, category = "MEDIA", visible = true),
        )
    }

    @Test
    fun `공지 상세는 이미지 순서를 포함한 모든 필드를 옮긴다`() {
        every { noticeService.get(id) } returns NoticeView(
            id = id,
            title = "제목",
            body = "본문",
            pinned = true,
            visible = false,
            viewCount = 52,
            publishedAt = firstTime,
            images = listOf(
                ContentImageView("notice/2.webp", "https://img.test/2.webp"),
                ContentImageView("notice/1.webp", "https://img.test/1.webp"),
            ),
            legacyIdx = 18,
            createdAt = secondTime,
            updatedAt = thirdTime,
        )

        assertThat(adapter.getNotice(id)).isEqualTo(
            AdminNotice(
                id = id,
                title = "제목",
                body = "본문",
                pinned = true,
                visible = false,
                viewCount = 52,
                publishedAt = firstTime,
                images = listOf(
                    AdminNoticeImage("notice/2.webp", "https://img.test/2.webp"),
                    AdminNoticeImage("notice/1.webp", "https://img.test/1.webp"),
                ),
                legacyIdx = 18,
                createdAt = secondTime,
                updatedAt = thirdTime,
            ),
        )
    }

    @Test
    fun `공지 목록은 검색 조건을 넘기고 항목과 페이지 메타를 모두 옮긴다`() {
        val view = NoticeSummaryView(
            id = id,
            title = "제목",
            pinned = true,
            visible = false,
            viewCount = 52,
            publishedAt = firstTime,
        )
        every { noticeService.getAdminPage("행사", "BODY", 2, 20) } returns PageResult(listOf(view), 41, 20, 2)

        val expected = AdminNoticeSummary(
            id = id,
            title = "제목",
            pinned = true,
            visible = false,
            viewCount = 52,
            publishedAt = firstTime,
        )
        assertThat(adapter.getNotices("행사", "BODY", 2, 20)).isEqualTo(PageResult(listOf(expected), 41, 20, 2))
    }

    @Test
    fun `문의 목록은 상태 조건을 넘기고 항목과 페이지 메타를 모두 옮긴다`() {
        val adminId = UUID.randomUUID()
        val view = InquiryView(
            id = id,
            name = "문의자",
            phone = "010-0000-0000",
            email = "inquiry@example.com",
            content = "문의 내용",
            status = InquiryStatus.DONE,
            adminMemo = "처리 메모",
            handledById = adminId,
            handledAt = secondTime,
            clientIp = "203.0.113.7",
            createdAt = firstTime,
        )
        every { inquiryService.getAdminPage("DONE", 2, 20) } returns PageResult(listOf(view), 41, 20, 2)

        val expected = AdminInquiry(
            id = id,
            name = "문의자",
            phone = "010-0000-0000",
            email = "inquiry@example.com",
            content = "문의 내용",
            status = "DONE",
            adminMemo = "처리 메모",
            handledById = adminId,
            handledAt = secondTime,
            clientIp = "203.0.113.7",
            createdAt = firstTime,
        )
        assertThat(adapter.getInquiries("DONE", 2, 20)).isEqualTo(PageResult(listOf(expected), 41, 20, 2))
    }

    @Test
    fun `이미지 업로드 URL 발급은 요청과 응답의 모든 필드를 옮긴다`() {
        every { contentImageService.issueUpload(ImageUploadCommand("NOTICE", "image/png", 2048, true)) } returns uploadTicket()

        val result = adapter.issueImageUpload(AdminImageUploadRequest("NOTICE", "image/png", 2048, true))

        assertThat(result).isEqualTo(
            AdminImageUploadTicket(
                key = "notice/a_thumb.png",
                uploadUrl = "https://upload.test/a_thumb.png",
                headers = mapOf("content-type" to "image/png"),
                publicUrl = "https://img.test/a_thumb.png",
                expiresAt = firstTime,
            ),
        )
    }

    @Test
    fun `이미지 업로드 URL 발급에서 썸네일 여부를 생략하면 원본으로 요청한다`() {
        every { contentImageService.issueUpload(ImageUploadCommand("NOTICE", "image/png", 2048, false)) } returns uploadTicket()

        val result = adapter.issueImageUpload(AdminImageUploadRequest("NOTICE", "image/png", 2048))

        assertThat(result.key).isEqualTo("notice/a_thumb.png")
    }

    private fun uploadTicket() = ImageUploadTicket(
        key = "notice/a_thumb.png",
        uploadUrl = "https://upload.test/a_thumb.png",
        headers = mapOf("content-type" to "image/png"),
        publicUrl = "https://img.test/a_thumb.png",
        expiresAt = firstTime,
    )

    private fun faqView() = FaqView(
        id = id,
        category = FaqCategory.HOSPITAL,
        question = "질문",
        answer = "답변",
        sortOrder = 7,
        visible = false,
        createdAt = firstTime,
        updatedAt = secondTime,
    )

    private fun adminFaq() = AdminFaq(
        id = id,
        category = "HOSPITAL",
        question = "질문",
        answer = "답변",
        sortOrder = 7,
        visible = false,
        createdAt = firstTime,
        updatedAt = secondTime,
    )
}
