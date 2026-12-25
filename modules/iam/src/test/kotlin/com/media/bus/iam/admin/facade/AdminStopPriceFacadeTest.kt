package com.media.bus.iam.admin.facade

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.result.type.CommonResult
import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.AuditTargetType
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.port.StopAdminPort
import com.media.bus.iam.port.dto.stop.StopBulkRegisterInfo
import com.media.bus.iam.port.dto.stop.StopPriceInfo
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
import java.math.BigDecimal
import java.time.OffsetDateTime
import java.util.*

@DisplayName("AdminStopPriceFacade")
class AdminStopPriceFacadeTest {

    private val port = mockk<StopAdminPort>()
    private val auditLogService = mockk<AuditLogService>(relaxUnitFun = true)
    private val facade = AdminStopPriceFacade(port, auditLogService)
    private val adminId = UUID.randomUUID()
    private val stopId = UUID.randomUUID()

    @Test
    fun `단가 수정은 바꾸기 전에 읽은 단가와 새 단가를 정류장 ID로 남긴다`() {
        val updated = price("2000.50")
        every { port.getStopPrice(stopId) } returns price("1000.00")
        every { port.updateStopPrice(stopId, BigDecimal("2000.50"), adminId) } returns updated

        assertThat(facade.updateStopPrice(stopId, BigDecimal("2000.50"), adminId)).isSameAs(updated)

        verifyOrder {
            port.getStopPrice(stopId)
            port.updateStopPrice(stopId, BigDecimal("2000.50"), adminId)
            auditLogService.adminAction(
                adminId,
                AuditAction.STOP_PRICE_CHANGE,
                AuditTargetType.STOP,
                stopId,
                "before" to mapOf("unitPrice" to "1000"),
                "after" to mapOf("unitPrice" to "2000.5"),
            )
        }
        confirmVerified(auditLogService)
    }

    @Test
    fun `일괄 등록은 대상 없이 건수만 남긴다`() {
        val result = StopBulkRegisterInfo(savedCount = 1, updatedCount = 2, skippedCount = 3, failedCount = 4, totalCount = 10)
        every { port.registerBulk() } returns result

        assertThat(facade.registerBulk(adminId)).isSameAs(result)

        verify(exactly = 1) {
            auditLogService.adminAction(
                adminId,
                AuditAction.STOP_BULK_REGISTER,
                AuditTargetType.STOP,
                null,
                "savedCount" to 1,
                "updatedCount" to 2,
                "skippedCount" to 3,
                "failedCount" to 4,
                "totalCount" to 10,
            )
        }
        confirmVerified(auditLogService)
    }

    @Test
    fun `단가 삭제는 지우기 전에 읽은 단가를 남기고 삭제가 실패하면 아무것도 남기지 않는다`() {
        val missing = UUID.randomUUID()
        val failure = BusinessException(CommonResult.VALIDATION_FAIL)
        every { port.getStopPrice(stopId) } returns price("1000.00")
        every { port.getStopPrice(missing) } returns null
        justRun { port.deleteStopPrice(stopId, adminId) }
        every { port.deleteStopPrice(missing, adminId) } throws failure

        facade.deleteStopPrice(stopId, adminId)
        val thrown = assertThrows<BusinessException> { facade.deleteStopPrice(missing, adminId) }

        assertThat(thrown).isSameAs(failure)
        verify(exactly = 1) {
            auditLogService.adminAction(adminId, AuditAction.STOP_PRICE_DELETE, AuditTargetType.STOP, stopId, "unitPrice" to "1000")
        }
        confirmVerified(auditLogService)
    }

    private fun price(unitPrice: String): StopPriceInfo {
        val now = OffsetDateTime.parse("2026-12-25T10:00:00+09:00")

        return StopPriceInfo(UUID.randomUUID(), stopId, BigDecimal(unitPrice), adminId, now, now)
    }
}
