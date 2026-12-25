package com.media.bus.iam.admin.facade

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.result.type.CommonResult
import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.AuditTargetType
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.port.ContentAdminPort
import com.media.bus.iam.port.dto.content.AdminInquiry
import com.media.bus.iam.port.dto.content.AdminInquiryStatusRequest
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
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.time.OffsetDateTime
import java.util.*

@DisplayName("AdminInquiryFacade")
class AdminInquiryFacadeTest {

    private val port = mockk<ContentAdminPort>()
    private val auditLogService = mockk<AuditLogService>(relaxUnitFun = true)
    private val facade = AdminInquiryFacade(port, auditLogService)
    private val adminId = UUID.randomUUID()
    private val inquiryId = UUID.randomUUID()

    @Test
    fun `목록은 건수만, 상세와 삭제는 문의 ID만 남긴다`() {
        val inquiry = inquiry("RECEIVED", null)
        val page = PageResult(listOf(inquiry), 21, 20, 1)
        every { port.getInquiries("RECEIVED", 1, 20) } returns page
        every { port.getInquiry(inquiryId) } returns inquiry
        justRun { port.deleteInquiry(inquiryId) }

        assertThat(facade.getInquiries(adminId, "RECEIVED", 1, 20)).isSameAs(page)
        assertThat(facade.getInquiry(adminId, inquiryId)).isSameAs(inquiry)
        facade.deleteInquiry(adminId, inquiryId)

        verifyOrder {
            port.getInquiries("RECEIVED", 1, 20)
            auditLogService.adminAction(adminId, AuditAction.INQUIRY_SEARCH, AuditTargetType.INQUIRY, null, "count" to 1)
            port.getInquiry(inquiryId)
            auditLogService.adminAction(adminId, AuditAction.INQUIRY_VIEW, AuditTargetType.INQUIRY, inquiryId)
            port.deleteInquiry(inquiryId)
            auditLogService.adminAction(adminId, AuditAction.INQUIRY_DELETE, AuditTargetType.INQUIRY, inquiryId)
        }
        confirmVerified(auditLogService)
    }

    @ParameterizedTest
    @CsvSource(
        nullValues = ["NULL"],
        value = [
            "RECEIVED, NULL, DONE, 더미 메모, true",
            "RECEIVED, 더미 메모, RECEIVED, 다른 메모, true",
            "DONE, 더미 메모, DONE, NULL, true",
            "RECEIVED, 더미 메모, DONE, 더미 메모, false",
            "DONE, NULL, DONE, NULL, false",
        ],
    )
    fun `상태 변경은 값이 같아도 이전 상태와 새 상태와 메모가 달라졌는지만 남긴다`(
        beforeStatus: String,
        beforeMemo: String?,
        afterStatus: String,
        afterMemo: String?,
        memoChanged: Boolean,
    ) {
        val request = AdminInquiryStatusRequest(afterStatus, afterMemo)
        val changed = inquiry(afterStatus, afterMemo)
        every { port.getInquiry(inquiryId) } returns inquiry(beforeStatus, beforeMemo)
        every { port.changeInquiryStatus(inquiryId, request, adminId) } returns changed

        assertThat(facade.changeStatus(adminId, inquiryId, request)).isSameAs(changed)

        verifyOrder {
            port.getInquiry(inquiryId)
            port.changeInquiryStatus(inquiryId, request, adminId)
            auditLogService.adminAction(
                adminId,
                AuditAction.INQUIRY_STATUS_CHANGE,
                AuditTargetType.INQUIRY,
                inquiryId,
                "before" to mapOf("status" to beforeStatus),
                "after" to mapOf("status" to afterStatus),
                "memoChanged" to memoChanged,
            )
        }
        confirmVerified(auditLogService)
    }

    @Test
    fun `조회나 변경이 실패하면 예외를 그대로 던지고 아무것도 남기지 않는다`() {
        val failure = BusinessException(CommonResult.VALIDATION_FAIL)
        val request = AdminInquiryStatusRequest("DONE")
        every { port.getInquiries(any(), any(), any()) } throws failure
        every { port.getInquiry(inquiryId) } returns inquiry("RECEIVED", null)
        every { port.changeInquiryStatus(inquiryId, request, adminId) } throws failure
        every { port.deleteInquiry(inquiryId) } throws failure

        val thrown = listOf(
            assertThrows<BusinessException> { facade.getInquiries(adminId, null, 0, 20) },
            assertThrows<BusinessException> { facade.changeStatus(adminId, inquiryId, request) },
            assertThrows<BusinessException> { facade.deleteInquiry(adminId, inquiryId) },
        )

        assertThat(thrown).allMatch { it === failure }
        verify(exactly = 0) { auditLogService.adminAction(any(), any(), any(), any(), *anyVararg()) }
    }

    private fun inquiry(status: String, memo: String?) = AdminInquiry(
        id = inquiryId,
        name = "더미",
        phone = "010-0000-0000",
        email = "dummy@example.com",
        content = "더미 내용",
        status = status,
        adminMemo = memo,
        handledById = null,
        handledAt = null,
        clientIp = null,
        createdAt = OffsetDateTime.parse("2026-12-25T10:00:00+09:00"),
    )
}
