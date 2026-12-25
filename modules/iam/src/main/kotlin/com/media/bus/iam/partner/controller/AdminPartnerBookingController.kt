package com.media.bus.iam.partner.controller

import com.media.bus.common.web.response.ApiResponse
import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.contract.security.annotation.CurrentMember
import com.media.bus.iam.partner.dto.AdminBookingConfirmation
import com.media.bus.iam.partner.dto.AdminPartnerBooking
import com.media.bus.iam.partner.dto.AdminPartnerBookingDetail
import com.media.bus.iam.partner.dto.ApprovePartnerBookingsRequest
import com.media.bus.iam.partner.dto.BookingConfirmResponse
import com.media.bus.iam.partner.dto.BookingProcessResponse
import com.media.bus.iam.partner.dto.CancelPartnerBookingApprovalsRequest
import com.media.bus.iam.partner.dto.ChangePartnerBookingHoldRequest
import com.media.bus.iam.partner.dto.ConfirmPartnerBookingsRequest
import com.media.bus.iam.partner.dto.PartnerBookingSetting
import com.media.bus.iam.partner.dto.RejectPartnerBookingsRequest
import com.media.bus.iam.partner.dto.RevertPartnerBookingConfirmsRequest
import com.media.bus.iam.partner.dto.UpdatePartnerBookingConfirmNotesRequest
import com.media.bus.iam.partner.dto.UpdatePartnerBookingConfirmRequest
import com.media.bus.iam.partner.dto.UpdatePartnerBookingSettingRequest
import com.media.bus.iam.partner.facade.AdminBookingConfirmFacade
import com.media.bus.iam.partner.facade.AdminPartnerBookingFacade
import com.media.bus.iam.port.dto.booking.PartnerBookingSearch
import com.media.bus.iam.support.ManagersOnly
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.web.bind.annotation.*
import java.time.LocalDate
import java.util.*

/** 파트너 부킹 관리 컨트롤러 */
@Tag(
    name = "어드민 파트너 부킹 관리",
    description = "모든 회사의 부킹 목록·상세, 건별 승인·반려·가부킹 취소·확정 되돌리기·기한 변경, 묶음 확정과 확정 정보 수정, 부킹 설정. " +
        "ADMIN_MASTER/ADMIN_DEVELOPER + MANAGE 권한 필요.",
)
@RestController
@ManagersOnly
@RequestMapping("/api/v1/admin/reservation/partner-bookings")
class AdminPartnerBookingController(
    private val adminPartnerBookingFacade: AdminPartnerBookingFacade,
    private val adminBookingConfirmFacade: AdminBookingConfirmFacade,
) {

    @Operation(
        summary = "부킹 목록",
        description = "신청한 때의 최신순. status는 부킹 상태 이름(그 밖은 400), createdFrom·createdTo는 신청일(한국 날짜, 양 끝 포함), " +
            "endedOnly는 확정 종료일이 오늘보다 앞인 확정만. page는 0부터, size는 1~100으로 맞춘다.",
    )
    @GetMapping
    fun search(
        @RequestParam(required = false) status: String?,
        @RequestParam(required = false) agencyId: UUID?,
        @RequestParam(required = false) bookingGroupId: UUID?,
        @RequestParam(required = false) keyword: String?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) createdFrom: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) createdTo: LocalDate?,
        @RequestParam(required = false) confirmGroupId: UUID?,
        @RequestParam(required = false) endedOnly: Boolean?,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "20") size: Int,
    ): ApiResponse<PageResult<AdminPartnerBooking>> {
        val condition = PartnerBookingSearch(status, agencyId, bookingGroupId, keyword, createdFrom, createdTo, confirmGroupId, endedOnly)

        return ApiResponse.success(adminPartnerBookingFacade.search(condition, page, size))
    }

    @Operation(summary = "부킹 상세", description = "이력은 오래된 것부터이고 처리한 사람의 이름이 나온다. 자동 만료는 SYSTEM이다. 없거나 회원 예약이면 R0017.")
    @GetMapping("/{bookingId}")
    fun findBooking(@PathVariable bookingId: UUID): ApiResponse<AdminPartnerBookingDetail> =
        ApiResponse.success(adminPartnerBookingFacade.findBooking(bookingId))

    @Operation(
        summary = "가부킹 승인",
        description = "건별로 처리하고 결과는 요청 순서다. 없음(R0017) → 가부킹 신청이 아님(R0006) → 거래 중지(A0063) → 등급 없음(R0015) 순서로 하나만 준다. " +
            "만료 시각이 지난 신청이면 이어서 같은 회사의 다른 요청과 겹침(R0014) → 회사 한도 초과(R0009)를 본다.",
    )
    @PostMapping("/approve")
    fun approve(
        @CurrentMember principal: MemberPrincipal,
        @RequestBody @Valid request: ApprovePartnerBookingsRequest,
    ): ApiResponse<BookingProcessResponse> = ApiResponse.success(
        adminPartnerBookingFacade.approve(principal.id, request.bookingIds, request.reason),
    )

    @Operation(
        summary = "확정 미리 확인",
        description = "저장하지 않고 확정과 같은 확인을 한다. confirmed는 확정할 수 있는지이고 items는 서버가 정한 등급·단가·지역이다.",
    )
    @PostMapping("/confirm/check")
    fun checkConfirm(@RequestBody @Valid request: ConfirmPartnerBookingsRequest): ApiResponse<BookingConfirmResponse> =
        ApiResponse.success(adminBookingConfirmFacade.checkConfirm(request))

    @Operation(
        summary = "확정",
        description = "같은 회사의 가부킹 완료를 한 그룹으로 모두 확정하거나 하나도 확정하지 않는다. 걸린 건은 confirmed=false와 failures로 모두 돌려준다. " +
            "단가는 요청 → 정류장 예외 단가 → 오늘 적용되는 등급별 단가 순서다.",
    )
    @PostMapping("/confirm")
    fun confirm(
        @CurrentMember principal: MemberPrincipal,
        @RequestBody @Valid request: ConfirmPartnerBookingsRequest,
    ): ApiResponse<BookingConfirmResponse> = ApiResponse.success(adminBookingConfirmFacade.confirm(principal.id, request))

    @Operation(
        summary = "확정 정보 수정",
        description = "고른 확정만 새 그룹으로 옮겨 기간·대상·부킹일·납부 방식과 단가·지역을 고친다. 계약 겹침만 다시 보고 items는 비어 있다.",
    )
    @PostMapping("/confirm/update")
    fun updateConfirm(
        @CurrentMember principal: MemberPrincipal,
        @RequestBody @Valid request: UpdatePartnerBookingConfirmRequest,
    ): ApiResponse<BookingConfirmResponse> = ApiResponse.success(adminBookingConfirmFacade.updateConfirm(principal.id, request))

    @Operation(summary = "확정 되돌리기", description = "건별로 가부킹 완료로 되돌린다. 정류장은 계속 잡혀 있고 만료는 없다. 사유는 필수다.")
    @PostMapping("/confirm/revert")
    fun revertConfirm(
        @CurrentMember principal: MemberPrincipal,
        @RequestBody @Valid request: RevertPartnerBookingConfirmsRequest,
    ): ApiResponse<BookingProcessResponse> =
        ApiResponse.success(adminPartnerBookingFacade.revertConfirm(principal.id, request.bookingIds, request.reason))

    @Operation(summary = "확정 글자 칸 수정", description = "시안·관리보고일자·교체·비고 네 칸을 보낸 값으로 바꾸고 빠진 칸은 비운다. 확정이 아니면 R0006.")
    @PutMapping("/{bookingId}/confirm-notes")
    fun updateConfirmNotes(
        @CurrentMember principal: MemberPrincipal,
        @PathVariable bookingId: UUID,
        @RequestBody @Valid request: UpdatePartnerBookingConfirmNotesRequest,
    ): ApiResponse<AdminBookingConfirmation> =
        ApiResponse.success(adminPartnerBookingFacade.updateConfirmNotes(principal.id, bookingId, request))

    @Operation(summary = "반려", description = "가부킹 신청을 건별로 반려한다. 사유는 필수이고 파트너에게 보인다.")
    @PostMapping("/reject")
    fun reject(
        @CurrentMember principal: MemberPrincipal,
        @RequestBody @Valid request: RejectPartnerBookingsRequest,
    ): ApiResponse<BookingProcessResponse> = ApiResponse.success(
        adminPartnerBookingFacade.reject(principal.id, request.bookingIds, request.reason),
    )

    @Operation(summary = "가부킹 취소", description = "가부킹 완료를 건별로 취소해 정류장을 푼다. 사유는 필수이고 파트너에게 보인다.")
    @PostMapping("/cancel-approval")
    fun cancelApproval(
        @CurrentMember principal: MemberPrincipal,
        @RequestBody @Valid request: CancelPartnerBookingApprovalsRequest,
    ): ApiResponse<BookingProcessResponse> =
        ApiResponse.success(adminPartnerBookingFacade.cancelApproval(principal.id, request.bookingIds, request.reason))

    @Operation(
        summary = "기한 변경",
        description = "가부킹 신청·완료의 만료 일시를 건별로 바꾼다. noExpiry가 참이면 만료 없음, 아니면 holdExpiresAt이 있어야 한다(둘 다 있거나 없으면 400).",
    )
    @PostMapping("/hold")
    fun changeHold(
        @CurrentMember principal: MemberPrincipal,
        @RequestBody @Valid request: ChangePartnerBookingHoldRequest,
    ): ApiResponse<BookingProcessResponse> = ApiResponse.success(adminPartnerBookingFacade.changeHold(principal.id, request))

    @Operation(summary = "부킹 설정 조회", description = "저장한 적이 없으면 만료 없음이다.")
    @GetMapping("/setting")
    fun findSetting(): ApiResponse<PartnerBookingSetting> = ApiResponse.success(adminPartnerBookingFacade.findSetting())

    @Operation(
        summary = "부킹 설정 변경",
        description = "noExpiry가 참이면 만료 없음, 아니면 defaultHoldDays(1~365)가 있어야 한다. 이미 있는 부킹의 만료 일시는 바뀌지 않는다.",
    )
    @PutMapping("/setting")
    fun updateSetting(
        @CurrentMember principal: MemberPrincipal,
        @RequestBody @Valid request: UpdatePartnerBookingSettingRequest,
    ): ApiResponse<PartnerBookingSetting> = ApiResponse.success(adminPartnerBookingFacade.updateSetting(principal.id, request))
}
