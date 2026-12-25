package com.media.bus.iam.admin.facade

import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.AuditTargetType
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.port.ContentAdminPort
import com.media.bus.iam.port.dto.content.AdminInquiry
import com.media.bus.iam.port.dto.content.AdminInquiryStatusRequest
import org.springframework.stereotype.Service
import java.util.*

/** 온라인 문의 처리 Facade. 조회와 변경을 감사 로그에 남기고, 문의 내용·연락처·메모 원문은 남기지 않는다 */
@Service
class AdminInquiryFacade(
    private val contentAdminPort: ContentAdminPort,
    private val auditLogService: AuditLogService,
) {

    fun getInquiries(
        adminId: UUID,
        status: String?,
        page: Int,
        size: Int,
    ): PageResult<AdminInquiry> {
        val inquiries = contentAdminPort.getInquiries(status, page, size)
        auditLogService.adminAction(
            adminId,
            AuditAction.INQUIRY_SEARCH,
            AuditTargetType.INQUIRY,
            null,
            "count" to inquiries.items.size,
        )

        return inquiries
    }

    fun getInquiry(adminId: UUID, id: UUID): AdminInquiry {
        val inquiry = contentAdminPort.getInquiry(id)
        auditLogService.adminAction(adminId, AuditAction.INQUIRY_VIEW, AuditTargetType.INQUIRY, id)

        return inquiry
    }

    /** 처리 상태를 바꾸고 바꾸기 전에 읽은 상태, 새 상태, 메모가 달라졌는지를 남긴다. 달라진 것이 없어도 남긴다 */
    fun changeStatus(
        adminId: UUID,
        id: UUID,
        request: AdminInquiryStatusRequest,
    ): AdminInquiry {
        val before = contentAdminPort.getInquiry(id)
        val changed = contentAdminPort.changeInquiryStatus(id, request, adminId)
        auditLogService.adminAction(
            adminId,
            AuditAction.INQUIRY_STATUS_CHANGE,
            AuditTargetType.INQUIRY,
            id,
            "before" to mapOf("status" to before.status),
            "after" to mapOf("status" to changed.status),
            "memoChanged" to (before.adminMemo.orEmpty() != changed.adminMemo.orEmpty()),
        )

        return changed
    }

    fun deleteInquiry(adminId: UUID, id: UUID) {
        contentAdminPort.deleteInquiry(id)
        auditLogService.adminAction(adminId, AuditAction.INQUIRY_DELETE, AuditTargetType.INQUIRY, id)
    }
}
