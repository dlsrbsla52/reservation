package com.media.bus.app.adapter

import com.media.bus.iam.port.ExistingSaleAdminPort
import com.media.bus.iam.port.dto.reservation.ExistingSaleSlotResult
import com.media.bus.iam.port.dto.reservation.ExistingSaleSlotRow
import com.media.bus.reservation.contract.dto.request.ExistingSaleRow
import com.media.bus.reservation.contract.dto.response.ExistingSaleRowResult
import com.media.bus.reservation.contract.service.ExistingSaleImportFacade
import org.springframework.stereotype.Component

/** iam 기존 판매분 넣기 → reservation 계약 어댑터 */
@Component
class IamExistingSaleAdminAdapter(
    private val existingSaleImportFacade: ExistingSaleImportFacade,
) : ExistingSaleAdminPort {

    override fun preview(rows: List<ExistingSaleSlotRow>): List<ExistingSaleSlotResult> {
        if (rows.isEmpty()) return emptyList()

        return callProvider { existingSaleImportFacade.preview(rows.map(::toRow)).map(::toResult) }
    }

    override fun importAll(rows: List<ExistingSaleSlotRow>): List<ExistingSaleSlotResult> {
        if (rows.isEmpty()) return emptyList()

        return callProvider { existingSaleImportFacade.importAll(rows.map(::toRow)).map(::toResult) }
    }

    private fun toRow(row: ExistingSaleSlotRow) = ExistingSaleRow(
        stopId = row.stopId,
        stopName = row.stopName,
        endDate = row.endDate,
    )

    private fun toResult(result: ExistingSaleRowResult) = ExistingSaleSlotResult(
        stopId = result.stopId,
        outcome = result.outcome.name,
        contractId = result.contractId,
        hasActiveBooking = result.hasActiveBooking,
    )
}
