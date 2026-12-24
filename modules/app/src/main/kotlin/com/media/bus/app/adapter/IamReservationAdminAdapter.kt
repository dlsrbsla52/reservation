package com.media.bus.app.adapter

import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.iam.port.ReservationAdminPort
import com.media.bus.iam.port.dto.reservation.AdminReservationDetail
import com.media.bus.iam.port.dto.reservation.AdminReservationView
import com.media.bus.iam.port.dto.reservation.AdminValueChange
import com.media.bus.reservation.contract.entity.enums.PaymentCycle
import com.media.bus.reservation.contract.entity.enums.PaymentMethod
import com.media.bus.reservation.reservation.dto.request.AdminReservationSearchCondition
import com.media.bus.reservation.reservation.dto.response.AdminReservationListResponse
import com.media.bus.reservation.reservation.dto.response.ReservationDetailResponse
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.reservation.service.ReservationFacade
import org.springframework.stereotype.Component
import java.time.OffsetDateTime
import java.util.*
import com.media.bus.iam.port.dto.reservation.CompleteToContractRequest as IamCompleteToContractRequest
import com.media.bus.reservation.reservation.dto.request.CompleteToContractRequest as ReservationCompleteToContractRequest

/** iam 관리자 예약 관리 → reservation 어댑터 */
@Component
class IamReservationAdminAdapter(
    private val reservationFacade: ReservationFacade,
) : ReservationAdminPort {

    override fun searchAdminReservations(
        status: String?,
        assigneeId: UUID?,
        stopId: UUID?,
        createdFrom: OffsetDateTime?,
        createdTo: OffsetDateTime?,
        page: Int,
        size: Int,
    ): PageResult<AdminReservationView> = callProvider {
        reservationFacade.searchAdminReservations(
            AdminReservationSearchCondition(
                status = parseOptionalCode(status, ReservationStatus::fromName),
                assigneeId = assigneeId,
                stopId = stopId,
                createdFrom = createdFrom,
                createdTo = createdTo,
            ),
            page,
            size,
        ).map(::toAdminReservationView)
    }

    override fun getReservationDetailForAdmin(reservationId: UUID): AdminReservationDetail =
        callProvider { toAdminReservationDetail(reservationFacade.getReservationDetailForAdmin(reservationId)) }

    override fun assignReservation(reservationId: UUID, assigneeId: UUID): AdminValueChange =
        callProvider { reservationFacade.assignReservation(reservationId, assigneeId).toAdminValueChange() }

    override fun updateReservationStatus(
        reservationId: UUID,
        status: String,
        note: String?,
    ): AdminValueChange = callProvider {
        reservationFacade.updateReservationStatus(
            reservationId,
            parseCode(status, ReservationStatus::fromName),
            note,
        ).toAdminValueChange()
    }

    override fun extendHold(reservationId: UUID, holdExpiresAt: OffsetDateTime): AdminValueChange =
        callProvider { reservationFacade.extendHold(reservationId, holdExpiresAt).toAdminValueChange() }

    override fun completeReservationToContract(reservationId: UUID, request: IamCompleteToContractRequest): AdminValueChange = callProvider {
        reservationFacade.completeReservationToContract(
            reservationId,
            ReservationCompleteToContractRequest(
                contractName = request.contractName,
                totalAmount = request.totalAmount,
                payAmount = request.payAmount,
                paymentCycle = parseCode(request.paymentCycle, PaymentCycle::fromName),
                paymentMethod = parseCode(request.paymentMethod, PaymentMethod::fromName),
                contractStartDate = request.contractStartDate,
                contractEndDate = request.contractEndDate,
                note = request.note,
            ),
        ).toAdminValueChange()
    }

    private fun toAdminReservationView(row: AdminReservationListResponse) = AdminReservationView(
        reservationId = row.reservationId,
        memberId = row.memberId,
        stopId = row.stopId,
        stopNumber = row.stopNumber,
        stopName = row.stopName,
        status = row.status.name,
        holdExpiresAt = row.holdExpiresAt,
        assigneeId = row.assigneeId,
        consultationRequestedAt = row.consultationRequestedAt,
        desiredContractStartDate = row.desiredContractStartDate,
        createdAt = row.createdAt,
    )

    private fun toAdminReservationDetail(detail: ReservationDetailResponse) =
        AdminReservationDetail(
            reservationId = detail.reservationId,
            memberId = detail.memberId,
            stopId = detail.stopId,
            stopNumber = detail.stopNumber,
            stopName = detail.stopName,
            status = detail.status.name,
            holdExpiresAt = detail.holdExpiresAt,
            consultationRequestedAt = detail.consultationRequestedAt,
            desiredContractStartDate = detail.desiredContractStartDate,
            createdAt = detail.createdAt,
            assigneeId = detail.assigneeId,
            consultations = detail.consultations.map {
                AdminReservationDetail.ConsultationHistory(
                    consultationId = it.consultationId,
                    status = it.status.name,
                    note = it.note,
                    createdAt = it.createdAt,
                )
            },
        )
}
