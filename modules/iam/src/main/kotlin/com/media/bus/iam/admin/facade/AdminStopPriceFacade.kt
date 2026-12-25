package com.media.bus.iam.admin.facade

import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.AuditTargetType
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.port.StopAdminPort
import com.media.bus.iam.port.dto.stop.*
import org.springframework.stereotype.Service
import java.math.BigDecimal
import java.util.*

/** 어드민 정류소 조회·등록·단가 조율 Facade. 등록과 단가 변경은 stop 저장이 끝난 뒤 트랜잭션 밖에서 감사 로그 한 줄을 남긴다 */
@Service
class AdminStopPriceFacade(
    private val stopAdminPort: StopAdminPort,
    private val auditLogService: AuditLogService,
) {

    /** 식별자(pk → stopId → arsNo → stopName 순)가 있으면 그 기준으로 모두 찾아 한 페이지로 돌려주고, 없으면 전체를 페이지로 조회한다. */
    fun findStops(
        pk: UUID?,
        stopId: String?,
        arsNo: String?,
        stopName: String?,
        keyword: String?,
        stopsType: String?,
        page: Int,
        size: Int,
    ): PageResult<StopInfo> {
        val found = when {
            pk != null -> stopAdminPort.getStopByPk(pk)
            stopId != null -> stopAdminPort.getStopByStopId(stopId)
            arsNo != null -> stopAdminPort.getStopsByArsNo(arsNo)
            stopName != null -> stopAdminPort.getStopByStopName(stopName)
            else -> return stopAdminPort.getStopPage(page, size, keyword, stopsType)
        }

        return PageResult(items = found, totalCnt = found.size.toLong(), pageRows = size, pageNum = 0)
    }

    fun getStopPrice(stopId: UUID): StopPriceInfo? = stopAdminPort.getStopPrice(stopId)

    /** 단가를 등록하고 새 단가를 남긴다 */
    fun createStopPrice(
        stopId: UUID,
        unitPrice: BigDecimal,
        adminId: UUID,
    ): StopPriceInfo {
        val created = stopAdminPort.createStopPrice(stopId, unitPrice, adminId)
        auditLogService.adminAction(
            adminId,
            AuditAction.STOP_PRICE_CREATE,
            AuditTargetType.STOP,
            stopId,
            "unitPrice" to priceText(created),
        )

        return created
    }

    /** 단가를 수정하고 바꾸기 전에 읽은 단가와 새 단가를 남긴다. 값이 같아도 남긴다 */
    fun updateStopPrice(
        stopId: UUID,
        unitPrice: BigDecimal,
        adminId: UUID,
    ): StopPriceInfo {
        val before = stopAdminPort.getStopPrice(stopId)
        val updated = stopAdminPort.updateStopPrice(stopId, unitPrice, adminId)
        auditLogService.adminAction(
            adminId,
            AuditAction.STOP_PRICE_CHANGE,
            AuditTargetType.STOP,
            stopId,
            "before" to mapOf("unitPrice" to priceText(before)),
            "after" to mapOf("unitPrice" to priceText(updated)),
        )

        return updated
    }

    /** 단가를 삭제하고 지우기 전에 읽은 단가를 남긴다 */
    fun deleteStopPrice(stopId: UUID, adminId: UUID) {
        val before = stopAdminPort.getStopPrice(stopId)
        stopAdminPort.deleteStopPrice(stopId, adminId)
        auditLogService.adminAction(
            adminId,
            AuditAction.STOP_PRICE_DELETE,
            AuditTargetType.STOP,
            stopId,
            "unitPrice" to priceText(before),
        )
    }

    /** 지도 영역 내 정류소 마커를 조회한다. 좌표 검증은 stop 모듈이 수행한다. */
    fun getStopsInBounds(
        swLat: String,
        swLng: String,
        neLat: String,
        neLng: String,
        limit: Int?,
        stopsType: String?,
    ): StopBoundsInfo =
        stopAdminPort.getStopsInBounds(swLat, swLng, neLat, neLng, limit, stopsType)

    /** 정류소를 수기로 등록하고 표준 정류소 ID를 남긴다 */
    fun createSimpleStop(request: SimpleStopCreateRequest, adminId: UUID) {
        stopAdminPort.createSimpleStop(request, adminId)
        auditLogService.adminAction(
            adminId,
            AuditAction.STOP_CREATE,
            AuditTargetType.STOP,
            null,
            "standardStopId" to request.stopId,
        )
    }

    /** 공공 API 전체 정류소를 일괄 등록하고 결과 건수를 남긴다. 장시간 작업이다. */
    fun registerBulk(adminId: UUID): StopBulkRegisterInfo {
        val result = stopAdminPort.registerBulk()
        auditLogService.adminAction(
            adminId,
            AuditAction.STOP_BULK_REGISTER,
            AuditTargetType.STOP,
            null,
            "savedCount" to result.savedCount,
            "updatedCount" to result.updatedCount,
            "skippedCount" to result.skippedCount,
            "failedCount" to result.failedCount,
            "totalCount" to result.totalCount,
        )

        return result
    }

    private fun priceText(price: StopPriceInfo?): String? = price?.unitPrice?.stripTrailingZeros()?.toPlainString()
}
