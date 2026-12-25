package com.media.bus.iam.admin.facade

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.result.type.CommonResult
import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.AuditTargetType
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.port.ContentAdminPort
import com.media.bus.iam.port.dto.content.AdminFaq
import com.media.bus.iam.port.dto.content.AdminFaqRequest
import com.media.bus.iam.port.dto.content.AdminNotice
import com.media.bus.iam.port.dto.content.AdminNoticeRequest
import com.media.bus.iam.port.dto.content.AdminPortfolio
import com.media.bus.iam.port.dto.content.AdminPortfolioRequest
import com.media.bus.iam.port.dto.content.AdminRegistered
import io.mockk.confirmVerified
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.*

@DisplayName("AdminContentFacade")
class AdminContentFacadeTest {

    private val port = mockk<ContentAdminPort>()
    private val auditLogService = mockk<AuditLogService>(relaxUnitFun = true)
    private val facade = AdminContentFacade(port, auditLogService)
    private val adminId = UUID.randomUUID()
    private val itemId = UUID.randomUUID()
    private val noticeRequest = AdminNoticeRequest(title = "더미 제목", body = "더미 본문")
    private val faqRequest = AdminFaqRequest(category = "MEDIA", question = "더미 질문", answer = "더미 답변")
    private val portfolioRequest = AdminPortfolioRequest(title = "더미 제목", category = "ETC", imageKey = "dummy", thumbnailKey = "dummy")

    @Test
    fun `공지 등록과 수정과 삭제는 저장이 끝난 뒤 공지 ID만 남긴다`() {
        val notice = mockk<AdminNotice> { every { id } returns itemId }
        every { port.createNotice(noticeRequest) } returns AdminRegistered(notice, created = true)
        every { port.updateNotice(itemId, noticeRequest) } returns notice
        justRun { port.deleteNotice(itemId) }

        assertThat(facade.createNotice(adminId, noticeRequest)).isSameAs(notice)
        assertThat(facade.updateNotice(adminId, itemId, noticeRequest)).isSameAs(notice)
        facade.deleteNotice(adminId, itemId)

        verifyOrder {
            port.createNotice(noticeRequest)
            auditLogService.adminAction(adminId, AuditAction.NOTICE_CREATE, AuditTargetType.NOTICE, itemId)
            port.updateNotice(itemId, noticeRequest)
            auditLogService.adminAction(adminId, AuditAction.NOTICE_CHANGE, AuditTargetType.NOTICE, itemId)
            port.deleteNotice(itemId)
            auditLogService.adminAction(adminId, AuditAction.NOTICE_DELETE, AuditTargetType.NOTICE, itemId)
        }
        confirmVerified(auditLogService)
    }

    @Test
    fun `FAQ 등록과 수정과 삭제는 FAQ ID만 남기고 순서 변경은 대상 없이 건수를 남긴다`() {
        val faq = mockk<AdminFaq> { every { id } returns itemId }
        val ids = listOf(itemId, UUID.randomUUID())
        every { port.createFaq(faqRequest) } returns faq
        every { port.updateFaq(itemId, faqRequest) } returns faq
        justRun { port.deleteFaq(itemId) }
        justRun { port.reorderFaqs(ids) }

        assertThat(facade.createFaq(adminId, faqRequest)).isSameAs(faq)
        assertThat(facade.updateFaq(adminId, itemId, faqRequest)).isSameAs(faq)
        facade.reorderFaqs(adminId, ids)
        facade.deleteFaq(adminId, itemId)

        verifyOrder {
            port.createFaq(faqRequest)
            auditLogService.adminAction(adminId, AuditAction.FAQ_CREATE, AuditTargetType.FAQ, itemId)
            port.updateFaq(itemId, faqRequest)
            auditLogService.adminAction(adminId, AuditAction.FAQ_CHANGE, AuditTargetType.FAQ, itemId)
            port.reorderFaqs(ids)
            auditLogService.adminAction(adminId, AuditAction.FAQ_REORDER, AuditTargetType.FAQ, null, "count" to 2)
            port.deleteFaq(itemId)
            auditLogService.adminAction(adminId, AuditAction.FAQ_DELETE, AuditTargetType.FAQ, itemId)
        }
        confirmVerified(auditLogService)
    }

    @Test
    fun `포트폴리오 등록과 수정과 삭제는 항목 ID만 남기고 순서 변경은 대상 없이 건수를 남긴다`() {
        val portfolio = mockk<AdminPortfolio> { every { id } returns itemId }
        val ids = listOf(itemId, UUID.randomUUID(), UUID.randomUUID())
        every { port.createPortfolio(portfolioRequest) } returns AdminRegistered(portfolio, created = true)
        every { port.updatePortfolio(itemId, portfolioRequest) } returns portfolio
        justRun { port.deletePortfolio(itemId) }
        justRun { port.reorderPortfolios(ids) }

        assertThat(facade.createPortfolio(adminId, portfolioRequest)).isSameAs(portfolio)
        assertThat(facade.updatePortfolio(adminId, itemId, portfolioRequest)).isSameAs(portfolio)
        facade.reorderPortfolios(adminId, ids)
        facade.deletePortfolio(adminId, itemId)

        verifyOrder {
            port.createPortfolio(portfolioRequest)
            auditLogService.adminAction(adminId, AuditAction.PORTFOLIO_CREATE, AuditTargetType.PORTFOLIO, itemId)
            port.updatePortfolio(itemId, portfolioRequest)
            auditLogService.adminAction(adminId, AuditAction.PORTFOLIO_CHANGE, AuditTargetType.PORTFOLIO, itemId)
            port.reorderPortfolios(ids)
            auditLogService.adminAction(adminId, AuditAction.PORTFOLIO_REORDER, AuditTargetType.PORTFOLIO, null, "count" to 3)
            port.deletePortfolio(itemId)
            auditLogService.adminAction(adminId, AuditAction.PORTFOLIO_DELETE, AuditTargetType.PORTFOLIO, itemId)
        }
        confirmVerified(auditLogService)
    }

    @Test
    fun `저장이 실패하면 예외를 그대로 던지고 아무것도 남기지 않는다`() {
        val failure = BusinessException(CommonResult.VALIDATION_FAIL)
        every { port.createNotice(any()) } throws failure
        every { port.updateFaq(any(), any()) } throws failure
        every { port.deletePortfolio(any()) } throws failure
        every { port.reorderPortfolios(any()) } throws failure

        val thrown = listOf(
            assertThrows<BusinessException> { facade.createNotice(adminId, noticeRequest) },
            assertThrows<BusinessException> { facade.updateFaq(adminId, itemId, faqRequest) },
            assertThrows<BusinessException> { facade.deletePortfolio(adminId, itemId) },
            assertThrows<BusinessException> { facade.reorderPortfolios(adminId, listOf(itemId)) },
        )

        assertThat(thrown).allMatch { it === failure }
        verify(exactly = 0) { auditLogService.adminAction(any(), any(), any(), any(), *anyVararg()) }
    }
}
