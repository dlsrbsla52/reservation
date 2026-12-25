package com.media.bus.iam.port

import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.iam.port.dto.reservation.AdminReservationDetail
import com.media.bus.iam.port.dto.reservation.AdminReservationView
import com.media.bus.iam.port.dto.reservation.AdminValueChange
import com.media.bus.iam.port.dto.reservation.CompleteToContractRequest
import java.time.OffsetDateTime
import java.util.*

/** 관리자 예약 관리가 쓰는 reservation 모듈 포트 */
interface ReservationAdminPort {

    /** 전체 예약을 조건부로 검색한다. page와 size는 허용 범위로 맞춘다. */
    fun searchAdminReservations(
        status: String?,
        assigneeId: UUID?,
        stopId: UUID?,
        createdFrom: OffsetDateTime?,
        createdTo: OffsetDateTime?,
        page: Int,
        size: Int,
    ): PageResult<AdminReservationView>

    /** 예약 상세를 조회한다. */
    fun getReservationDetailForAdmin(reservationId: UUID): AdminReservationDetail

    /** 예약 담당자를 지정한다. */
    fun assignReservation(reservationId: UUID, assigneeId: UUID): AdminValueChange

    /** 예약 상태를 변경하고 상담 기록을 추가한다. */
    fun updateReservationStatus(
        reservationId: UUID,
        status: String,
        note: String?,
    ): AdminValueChange

    /** 진행 중인 예약의 선점 만료 일시를 변경한다. */
    fun extendHold(reservationId: UUID, holdExpiresAt: OffsetDateTime): AdminValueChange

    /** 예약을 완료 처리하고 광고 계약으로 전환한다. */
    fun completeReservationToContract(reservationId: UUID, request: CompleteToContractRequest): AdminValueChange
}
