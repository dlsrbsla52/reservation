package com.media.bus.iam.admin.facade

import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.AuditTargetType
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.port.ReservationAdminPort
import com.media.bus.iam.port.dto.reservation.AdminReservationDetail
import com.media.bus.iam.port.dto.reservation.AdminReservationView
import com.media.bus.iam.port.dto.reservation.AdminValueChange
import com.media.bus.iam.port.dto.reservation.CompleteToContractRequest
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.OffsetDateTime
import java.util.*

/** 어드민 예약 처리 조율 Facade */
@Service
class AdminReservationFacade(
    private val reservationAdminPort: ReservationAdminPort,
    private val auditLogService: AuditLogService,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    fun searchAdminReservations(
        status: String?,
        assigneeId: UUID?,
        stopId: UUID?,
        createdFrom: String?,
        createdTo: String?,
        page: Int,
        size: Int,
    ): PageResult<AdminReservationView> {
        val rawPage = reservationAdminPort.searchAdminReservations(status, assigneeId, stopId, createdFrom, createdTo, page, size)

        log.debug("[AdminReservationFacade] 예약 목록 조회 완료: page={}, size={}, count={}", page, size, rawPage.items?.size ?: 0)

        return PageResult(
            items = rawPage.items ?: emptyList(),
            totalCnt = rawPage.totalCnt ?: 0L,
            pageRows = rawPage.pageRows ?: size,
            pageNum = rawPage.pageNum ?: page,
        )
    }

    fun getReservationDetailForAdmin(reservationId: UUID): AdminReservationDetail {
        return reservationAdminPort.getReservationDetailForAdmin(reservationId)
    }

    fun assignReservation(
        requesterId: UUID,
        reservationId: UUID,
        assigneeId: UUID,
    ) {
        val change = reservationAdminPort.assignReservation(reservationId, assigneeId)
        record(requesterId, AuditAction.RESERVATION_ASSIGN, reservationId, change)
    }

    fun updateReservationStatus(
        requesterId: UUID,
        reservationId: UUID,
        status: String,
        note: String?,
    ) {
        val change = reservationAdminPort.updateReservationStatus(reservationId, status, note)
        record(requesterId, AuditAction.RESERVATION_STATUS_CHANGE, reservationId, change)
    }

    fun extendHold(
        requesterId: UUID,
        reservationId: UUID,
        holdExpiresAt: OffsetDateTime,
    ) {
        val change = reservationAdminPort.extendHold(reservationId, holdExpiresAt)
        record(requesterId, AuditAction.RESERVATION_HOLD_CHANGE, reservationId, change)
    }

    fun completeReservationToContract(
        requesterId: UUID,
        reservationId: UUID,
        request: CompleteToContractRequest,
    ) {
        val change = reservationAdminPort.completeReservationToContract(reservationId, request)
        record(requesterId, AuditAction.RESERVATION_COMPLETE, reservationId, change)
    }

    private fun record(
        requesterId: UUID,
        action: String,
        reservationId: UUID,
        change: AdminValueChange,
    ) =
        auditLogService.adminChange(requesterId, action, AuditTargetType.RESERVATION, reservationId, change.before, change.after)
}
