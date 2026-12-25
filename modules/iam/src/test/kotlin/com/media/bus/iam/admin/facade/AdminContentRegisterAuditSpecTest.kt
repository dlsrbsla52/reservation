package com.media.bus.iam.admin.facade

import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.AuditTargetType
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.port.ContentAdminPort
import com.media.bus.iam.port.dto.content.AdminNotice
import com.media.bus.iam.port.dto.content.AdminNoticeRequest
import com.media.bus.iam.port.dto.content.AdminPortfolio
import com.media.bus.iam.port.dto.content.AdminPortfolioRequest
import com.media.bus.iam.port.dto.content.AdminRegistered
import io.mockk.confirmVerified
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.util.*

/** 새로 만든 콘텐츠만 감사 로그에 남기는지 고정한다 */
@DisplayName("콘텐츠 등록의 감사 로그")
class AdminContentRegisterAuditSpecTest {

    private val port = mockk<ContentAdminPort>()
    private val auditLogService = mockk<AuditLogService>(relaxUnitFun = true)
    private val facade = AdminContentFacade(port, auditLogService)
    private val adminId = UUID.randomUUID()
    private val itemId = UUID.randomUUID()
    private val notice = mockk<AdminNotice> { every { id } returns itemId }
    private val portfolio = mockk<AdminPortfolio> { every { id } returns itemId }
    private val noticeRequest = AdminNoticeRequest(title = "더미 제목", body = "더미 본문")
    private val portfolioRequest = AdminPortfolioRequest(title = "더미 제목", category = "ETC", imageKey = "dummy", thumbnailKey = "dummy")

    @Test
    fun `이미 있던 공지를 돌려받으면 그대로 돌려주고 감사 로그를 남기지 않는다`() {
        every { port.createNotice(noticeRequest) } returns AdminRegistered(notice, created = false)

        assertThat(facade.createNotice(adminId, noticeRequest)).isSameAs(notice)

        verify(exactly = 0) { auditLogService.adminAction(any(), any(), any(), any(), *anyVararg()) }
        confirmVerified(auditLogService)
    }

    @Test
    fun `이미 있던 포트폴리오를 돌려받으면 그대로 돌려주고 감사 로그를 남기지 않는다`() {
        every { port.createPortfolio(portfolioRequest) } returns AdminRegistered(portfolio, created = false)

        assertThat(facade.createPortfolio(adminId, portfolioRequest)).isSameAs(portfolio)

        verify(exactly = 0) { auditLogService.adminAction(any(), any(), any(), any(), *anyVararg()) }
        confirmVerified(auditLogService)
    }

    @Test
    fun `공지를 새로 만들면 그대로 돌려주고 감사 로그를 한 줄 남긴다`() {
        every { port.createNotice(noticeRequest) } returns AdminRegistered(notice, created = true)

        assertThat(facade.createNotice(adminId, noticeRequest)).isSameAs(notice)

        verify(exactly = 1) { auditLogService.adminAction(adminId, AuditAction.NOTICE_CREATE, AuditTargetType.NOTICE, itemId) }
        confirmVerified(auditLogService)
    }

    @Test
    fun `포트폴리오를 새로 만들면 그대로 돌려주고 감사 로그를 한 줄 남긴다`() {
        every { port.createPortfolio(portfolioRequest) } returns AdminRegistered(portfolio, created = true)

        assertThat(facade.createPortfolio(adminId, portfolioRequest)).isSameAs(portfolio)

        verify(exactly = 1) { auditLogService.adminAction(adminId, AuditAction.PORTFOLIO_CREATE, AuditTargetType.PORTFOLIO, itemId) }
        confirmVerified(auditLogService)
    }
}
