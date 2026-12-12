package com.media.bus.reservation.reservation.dto.response

import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import io.swagger.v3.oas.annotations.media.Schema
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

/** 회원 본인의 예약 상세 응답 DTO. 상담 메모와 담당자는 관리자만 보는 값이라 담지 않는다. */
@Schema(description = "내 예약 상세")
data class MyReservationDetailResponse(
    @param:Schema(description = "예약 ID")
    val reservationId: UUID,

    @param:Schema(description = "회원 ID")
    val memberId: UUID,

    @param:Schema(description = "정류소 PK (UUID)")
    val stopId: UUID,

    @param:Schema(description = "정류소 번호 (STOPS_NO) — 정류소를 조회하지 못하면 null", nullable = true)
    val stopNumber: String?,

    @param:Schema(description = "정류소 이름 — 정류소를 조회하지 못하거나 삭제됐으면 null", nullable = true)
    val stopName: String?,

    @param:Schema(description = "현재 상태")
    val status: ReservationStatus,

    @param:Schema(description = "선점 만료 일시 — 진행 중(PENDING/CONSULTING)일 때만 값이 있다", nullable = true)
    val holdExpiresAt: OffsetDateTime?,

    @param:Schema(description = "상담 요청 일시")
    val consultationRequestedAt: OffsetDateTime,

    @param:Schema(description = "계약 시작 희망 일자")
    val desiredContractStartDate: LocalDate,

    @param:Schema(description = "예약 생성 일시")
    val createdAt: OffsetDateTime,

    @param:Schema(description = "상담 이력 (생성일 오름차순)")
    val consultations: List<ConsultationStep>,
) {

    @Schema(name = "MyReservationConsultationStep", description = "상담 진행 단계")
    data class ConsultationStep(
        val status: ReservationStatus,
        val createdAt: OffsetDateTime,
    )

    companion object {

        fun of(
            detail: ReservationDetailResponse,
            stopNumber: String?,
            stopName: String?,
        ) = MyReservationDetailResponse(
            reservationId = detail.reservationId,
            memberId = detail.memberId,
            stopId = detail.stopId,
            stopNumber = stopNumber,
            stopName = stopName,
            status = detail.status,
            holdExpiresAt = detail.holdExpiresAt,
            consultationRequestedAt = detail.consultationRequestedAt,
            desiredContractStartDate = detail.desiredContractStartDate,
            createdAt = detail.createdAt,
            consultations = detail.consultations.map { ConsultationStep(it.status, it.createdAt) },
        )
    }
}
