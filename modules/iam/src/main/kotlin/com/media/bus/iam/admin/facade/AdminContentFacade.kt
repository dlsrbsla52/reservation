package com.media.bus.iam.admin.facade

import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.AuditTargetType
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.port.ContentAdminPort
import com.media.bus.iam.port.dto.content.AdminFaq
import com.media.bus.iam.port.dto.content.AdminFaqRequest
import com.media.bus.iam.port.dto.content.AdminNotice
import com.media.bus.iam.port.dto.content.AdminNoticeRequest
import com.media.bus.iam.port.dto.content.AdminNoticeSummary
import com.media.bus.iam.port.dto.content.AdminPortfolio
import com.media.bus.iam.port.dto.content.AdminPortfolioRequest
import org.springframework.stereotype.Service
import java.util.*

/** 공지·FAQ·포트폴리오 관리 Facade. 값을 바꾸면 content 저장이 끝난 뒤 트랜잭션 밖에서 감사 로그 한 줄을 남기고, 제목과 본문은 남기지 않는다 */
@Service
class AdminContentFacade(
    private val contentAdminPort: ContentAdminPort,
    private val auditLogService: AuditLogService,
) {

    fun getNotices(
        keyword: String?,
        searchType: String?,
        page: Int,
        size: Int,
    ): PageResult<AdminNoticeSummary> = contentAdminPort.getNotices(keyword, searchType, page, size)

    fun getNotice(id: UUID): AdminNotice = contentAdminPort.getNotice(id)

    /** 공지를 등록한다. 이미 있던 글을 돌려받으면 바뀐 것이 없으므로 감사 로그를 남기지 않는다 */
    fun createNotice(adminId: UUID, request: AdminNoticeRequest): AdminNotice {
        val registered = contentAdminPort.createNotice(request)

        if (registered.created) {
            auditLogService.adminAction(adminId, AuditAction.NOTICE_CREATE, AuditTargetType.NOTICE, registered.item.id)
        }

        return registered.item
    }

    fun updateNotice(
        adminId: UUID,
        id: UUID,
        request: AdminNoticeRequest,
    ): AdminNotice {
        val updated = contentAdminPort.updateNotice(id, request)
        auditLogService.adminAction(adminId, AuditAction.NOTICE_CHANGE, AuditTargetType.NOTICE, id)

        return updated
    }

    fun deleteNotice(adminId: UUID, id: UUID) {
        contentAdminPort.deleteNotice(id)
        auditLogService.adminAction(adminId, AuditAction.NOTICE_DELETE, AuditTargetType.NOTICE, id)
    }

    fun getFaqs(): List<AdminFaq> = contentAdminPort.getFaqs()

    fun createFaq(adminId: UUID, request: AdminFaqRequest): AdminFaq {
        val created = contentAdminPort.createFaq(request)
        auditLogService.adminAction(adminId, AuditAction.FAQ_CREATE, AuditTargetType.FAQ, created.id)

        return created
    }

    fun updateFaq(
        adminId: UUID,
        id: UUID,
        request: AdminFaqRequest,
    ): AdminFaq {
        val updated = contentAdminPort.updateFaq(id, request)
        auditLogService.adminAction(adminId, AuditAction.FAQ_CHANGE, AuditTargetType.FAQ, id)

        return updated
    }

    fun deleteFaq(adminId: UUID, id: UUID) {
        contentAdminPort.deleteFaq(id)
        auditLogService.adminAction(adminId, AuditAction.FAQ_DELETE, AuditTargetType.FAQ, id)
    }

    /** FAQ 순서를 바꾸고 대상 ID 없이 건수를 남긴다 */
    fun reorderFaqs(adminId: UUID, ids: List<UUID>) {
        contentAdminPort.reorderFaqs(ids)
        auditLogService.adminAction(adminId, AuditAction.FAQ_REORDER, AuditTargetType.FAQ, null, "count" to ids.size)
    }

    fun getPortfolios(
        category: String?,
        keyword: String?,
        page: Int,
        size: Int,
    ): PageResult<AdminPortfolio> = contentAdminPort.getPortfolios(category, keyword, page, size)

    fun getPortfolio(id: UUID): AdminPortfolio = contentAdminPort.getPortfolio(id)

    /** 포트폴리오를 등록한다. 이미 있던 항목을 돌려받으면 바뀐 것이 없으므로 감사 로그를 남기지 않는다 */
    fun createPortfolio(adminId: UUID, request: AdminPortfolioRequest): AdminPortfolio {
        val registered = contentAdminPort.createPortfolio(request)

        if (registered.created) {
            auditLogService.adminAction(adminId, AuditAction.PORTFOLIO_CREATE, AuditTargetType.PORTFOLIO, registered.item.id)
        }

        return registered.item
    }

    fun updatePortfolio(
        adminId: UUID,
        id: UUID,
        request: AdminPortfolioRequest,
    ): AdminPortfolio {
        val updated = contentAdminPort.updatePortfolio(id, request)
        auditLogService.adminAction(adminId, AuditAction.PORTFOLIO_CHANGE, AuditTargetType.PORTFOLIO, id)

        return updated
    }

    fun deletePortfolio(adminId: UUID, id: UUID) {
        contentAdminPort.deletePortfolio(id)
        auditLogService.adminAction(adminId, AuditAction.PORTFOLIO_DELETE, AuditTargetType.PORTFOLIO, id)
    }

    /** 포트폴리오 순서를 바꾸고 대상 ID 없이 건수를 남긴다 */
    fun reorderPortfolios(adminId: UUID, ids: List<UUID>) {
        contentAdminPort.reorderPortfolios(ids)
        auditLogService.adminAction(adminId, AuditAction.PORTFOLIO_REORDER, AuditTargetType.PORTFOLIO, null, "count" to ids.size)
    }
}
