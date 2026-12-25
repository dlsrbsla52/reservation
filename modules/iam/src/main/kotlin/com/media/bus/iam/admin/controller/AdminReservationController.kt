package com.media.bus.iam.admin.controller

import com.media.bus.common.web.response.ApiResponse
import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.contract.security.annotation.CurrentMember
import com.media.bus.iam.admin.dto.AssignReservationRequest
import com.media.bus.iam.admin.dto.ExtendHoldRequest
import com.media.bus.iam.admin.dto.UpdateReservationStatusRequest
import com.media.bus.iam.admin.facade.AdminReservationFacade
import com.media.bus.iam.port.dto.reservation.AdminReservationDetail
import com.media.bus.iam.port.dto.reservation.AdminReservationView
import com.media.bus.iam.port.dto.reservation.CompleteToContractRequest
import com.media.bus.iam.support.ManagersOnly
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.web.bind.annotation.*
import java.time.OffsetDateTime
import java.util.*

/** 어드민 사이트 전용 예약 관리 컨트롤러 */
@Tag(
    name = "어드민 예약 관리",
    description = "어드민 사이트 전용 예약 관리 API. ADMIN_MASTER/ADMIN_DEVELOPER + MANAGE 권한 필요.",
)
@RestController
@ManagersOnly
@RequestMapping("/api/v1/admin/reservation")
class AdminReservationController(
    private val adminReservationFacade: AdminReservationFacade,
) {

    /** 전체 예약 조건부 페이징 검색 */
    @Operation(
        summary = "전체 예약 조건 검색",
        description = "상태, 담당자 ID, 정류소 ID, 상담 신청 기간 등을 필터링하여 전체 예약을 페이징 검색합니다. " +
            "신청 기간은 ISO-8601 일시이고, 비우면 조건이 없습니다.",
    )
    @GetMapping("/reservations")
    fun searchAdminReservations(
        @RequestParam(required = false) status: String?,
        @RequestParam(required = false) assigneeId: UUID?,
        @RequestParam(required = false) stopId: UUID?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
        createdFrom: OffsetDateTime?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
        createdTo: OffsetDateTime?,
        @Parameter(description = "0-base 페이지 번호") @RequestParam(defaultValue = "0") page: Int,
        @Parameter(description = "페이지 크기") @RequestParam(defaultValue = "20") size: Int,
    ): ApiResponse<PageResult<AdminReservationView>> =
        ApiResponse.success(
            adminReservationFacade.searchAdminReservations(status, assigneeId, stopId, createdFrom, createdTo, page, size),
        )

    /** 예약 단건 상세 조회 */
    @Operation(
        summary = "예약 상세 조회",
        description = "특정 예약의 상세 정보와 상담 로그 전체를 함께 조회합니다.",
    )
    @GetMapping("/reservations/{reservationId}")
    fun getReservationDetailForAdmin(@PathVariable reservationId: UUID): ApiResponse<AdminReservationDetail> =
        ApiResponse.success(adminReservationFacade.getReservationDetailForAdmin(reservationId))

    /** 예약 담당자 지정 */
    @Operation(
        summary = "예약 담당자 배정",
        description = "특정 예약에 담당 어드민을 배정 또는 변경합니다. " +
            "담당자는 활성 상태인 관리자여야 합니다(아니면 400 A0029, 없는 회원이면 404 00256).",
    )
    @PutMapping("/reservations/{reservationId}/assignee")
    fun assignReservation(
        @CurrentMember requester: MemberPrincipal,
        @PathVariable reservationId: UUID,
        @RequestBody @Valid request: AssignReservationRequest,
    ): ApiResponse<Unit?> {
        adminReservationFacade.assignReservation(requester.id, reservationId, request.assigneeId)

        return ApiResponse.successWithMessage("예약 담당자가 배정되었습니다.")
    }

    /** 예약 상태 변경 */
    @Operation(
        summary = "예약 상태 변경",
        description = "예약의 상태를 변경하고 상담 로그(메모)를 누적 기록합니다. COMPLETED는 받지 않습니다(R0006). 완료는 계약 전환 API로만 합니다.",
    )
    @PutMapping("/reservations/{reservationId}/status")
    fun updateReservationStatus(
        @CurrentMember requester: MemberPrincipal,
        @PathVariable reservationId: UUID,
        @RequestBody @Valid request: UpdateReservationStatusRequest,
    ): ApiResponse<Unit?> {
        adminReservationFacade.updateReservationStatus(requester.id, reservationId, request.status, request.note)

        return ApiResponse.successWithMessage("예약 상태 및 상담 기록이 반영되었습니다.")
    }

    /** 선점 기간 연장 */
    @Operation(
        summary = "선점 기간 연장",
        description = "진행 중(PENDING/CONSULTING)인 예약의 선점 만료 일시를 변경합니다. 만료 일시는 현재 시각 이후여야 합니다.",
    )
    @PutMapping("/reservations/{reservationId}/hold")
    fun extendHold(
        @CurrentMember requester: MemberPrincipal,
        @PathVariable reservationId: UUID,
        @RequestBody @Valid request: ExtendHoldRequest,
    ): ApiResponse<Unit?> {
        adminReservationFacade.extendHold(requester.id, reservationId, request.holdExpiresAt)

        return ApiResponse.successWithMessage("선점 기간이 변경되었습니다.")
    }

    /** 예약 완료 및 계약 생성 */
    @Operation(
        summary = "예약 완료 및 계약 생성",
        description = "예약을 상담 완료(COMPLETED) 처리하고 연계된 광고 계약(Contract)을 신규 생성합니다. " +
            "배정된 담당자가 활성 상태인 관리자가 아니면 전환하지 않습니다(400 A0029, 없는 회원이면 404 00256). 배정이 없으면 담당자 없이 전환합니다.",
    )
    @PostMapping("/reservations/{reservationId}/complete-to-contract")
    fun completeReservationToContract(
        @CurrentMember requester: MemberPrincipal,
        @PathVariable reservationId: UUID,
        @RequestBody @Valid request: CompleteToContractRequest,
    ): ApiResponse<Unit?> {
        adminReservationFacade.completeReservationToContract(requester.id, reservationId, request)

        return ApiResponse.successWithMessage("예약이 완료되었으며, 신규 계약서가 발행되었습니다.")
    }
}
