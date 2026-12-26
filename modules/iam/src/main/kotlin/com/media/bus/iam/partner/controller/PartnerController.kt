package com.media.bus.iam.partner.controller

import com.media.bus.common.web.response.ApiResponse
import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.contract.security.annotation.Authorize
import com.media.bus.contract.security.annotation.CurrentMember
import com.media.bus.iam.partner.dto.CreatePartnerBookingRequest
import com.media.bus.iam.partner.dto.PartnerBoardStop
import com.media.bus.iam.partner.dto.PartnerBooking
import com.media.bus.iam.partner.dto.PartnerBookingCreateResponse
import com.media.bus.iam.partner.dto.PartnerBookingDetail
import com.media.bus.iam.partner.dto.PartnerMe
import com.media.bus.iam.partner.dto.PartnerStop
import com.media.bus.iam.partner.facade.PartnerBookingApiFacade
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.web.bind.annotation.*
import java.time.LocalDate
import java.util.*

/** 파트너 회사 직원의 정류장 찾기·부킹 신청·조회·취소 컨트롤러 */
@Tag(
    name = "파트너 부킹",
    description = "파트너 회사 직원이 정류장을 찾고 부킹을 신청·조회·취소한다. 회사는 로그인 정보에서 정한다. 조회는 READ, 신청과 취소는 WRITE 권한이 필요하다.",
)
@RestController
@RequestMapping("/api/v1/partner")
class PartnerController(
    private val partnerBookingApiFacade: PartnerBookingApiFacade,
) {

    /** 로그인한 파트너와 회사, 부킹 한도를 조회한다 */
    @Operation(summary = "내 정보", description = "회사의 동시 부킹 한도와 사용 수, 이 직원이 마지막 신청에 쓴 담당자(lastContact)를 돌려준다.")
    @Authorize(types = [MemberType.PARTNER], permissions = [Permission.READ])
    @GetMapping("/me")
    fun getMe(@CurrentMember partner: MemberPrincipal): ApiResponse<PartnerMe> = ApiResponse.success(partnerBookingApiFacade.getMe(partner.id))

    /** 부킹할 수 있는 정류장을 찾는다 */
    @Operation(
        summary = "정류장 찾기",
        description = "부킹할 수 있는 정류장만 이름순으로 돌려준다. 개월 수가 있으면 [시작일, 시작일 + 개월 수)와 겹치는 계약만 BOOKED로 본다.",
    )
    @Authorize(types = [MemberType.PARTNER], permissions = [Permission.READ])
    @GetMapping("/stops")
    fun findStops(
        @CurrentMember partner: MemberPrincipal,
        @Parameter(description = "정류장 이름·번호 검색어") @RequestParam(required = false) keyword: String?,
        @Parameter(description = "희망 시작일(오늘 이후)") @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) startDate: LocalDate,
        @Parameter(description = "계약 개월 수(1~60)") @RequestParam(required = false) contractMonths: Int?,
        @Parameter(description = "0-base 페이지 번호") @RequestParam(defaultValue = "0") page: Int,
        @Parameter(description = "페이지 크기") @RequestParam(defaultValue = "20") size: Int,
    ): ApiResponse<PageResult<PartnerStop>> =
        ApiResponse.success(partnerBookingApiFacade.findStops(partner.id, keyword, startDate, contractMonths, page, size))

    /** 정류장 ID나 번호로 부킹할 수 있는지 확인한다 */
    @Operation(
        summary = "정류장 확인",
        description = "9자리 정류장 ID나 4·5자리 번호와 정확히 맞는 부킹 가능 정류장. 번호가 같은 정류장이 여럿이면 모두 돌려주고, 없으면 빈 목록이다.",
    )
    @Authorize(types = [MemberType.PARTNER], permissions = [Permission.READ])
    @GetMapping("/stops/check")
    fun checkStop(
        @CurrentMember partner: MemberPrincipal,
        @Parameter(description = "9자리 정류장 ID 또는 4·5자리 정류장 번호") @RequestParam code: String,
        @Parameter(description = "희망 시작일(오늘 이후)") @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) startDate: LocalDate,
        @Parameter(description = "계약 개월 수(1~60)") @RequestParam(required = false) contractMonths: Int?,
    ): ApiResponse<List<PartnerStop>> = ApiResponse.success(partnerBookingApiFacade.checkStop(partner.id, code, startDate, contractMonths))

    /** 지금 잡혀 있거나 계약 중인 정류장을 조회한다 */
    @Operation(
        summary = "부킹 현황판",
        description = "다른 회사의 부킹과 판매된 계약까지 정류장, 지역, 상태, 광고 종료일을 최신순으로 돌려준다. 회사와 병원 이름은 없다.",
    )
    @Authorize(types = [MemberType.PARTNER], permissions = [Permission.READ])
    @GetMapping("/booking-board")
    fun findBoard(
        @CurrentMember partner: MemberPrincipal,
        @Parameter(description = "정류장 이름·번호 검색어") @RequestParam(required = false) keyword: String?,
        @Parameter(description = "0-base 페이지 번호") @RequestParam(defaultValue = "0") page: Int,
        @Parameter(description = "페이지 크기") @RequestParam(defaultValue = "20") size: Int,
    ): ApiResponse<PageResult<PartnerBoardStop>> = ApiResponse.success(partnerBookingApiFacade.findBoard(partner.id, keyword, page, size))

    /** 고른 정류장들을 부킹 신청한다 */
    @Operation(
        summary = "부킹 신청",
        description = "정류장마다 선착순으로 잡고 정류장별 결과를 요청 순서로 돌려준다. 모두 없는 정류장이거나 부킹할 수 없는 정류장이면 bookingGroupId가 없다.",
    )
    @Authorize(types = [MemberType.PARTNER], permissions = [Permission.WRITE])
    @PostMapping("/bookings")
    fun create(
        @CurrentMember partner: MemberPrincipal,
        @RequestBody @Valid request: CreatePartnerBookingRequest,
    ): ApiResponse<PartnerBookingCreateResponse> = ApiResponse.success(partnerBookingApiFacade.create(partner.id, request))

    /** 우리 회사 부킹 목록을 조회한다 */
    @Operation(summary = "내 부킹 목록", description = "동료가 신청한 것까지 우리 회사 부킹을 최신순으로 돌려준다.")
    @Authorize(types = [MemberType.PARTNER], permissions = [Permission.READ])
    @GetMapping("/bookings")
    fun findBookings(
        @CurrentMember partner: MemberPrincipal,
        @Parameter(description = "정류장 이름·번호 검색어") @RequestParam(required = false) keyword: String?,
        @Parameter(description = "부킹 상태(PENDING, APPROVED, CONFIRMED 등)") @RequestParam(required = false) status: String?,
        @Parameter(description = "0-base 페이지 번호") @RequestParam(defaultValue = "0") page: Int,
        @Parameter(description = "페이지 크기") @RequestParam(defaultValue = "20") size: Int,
    ): ApiResponse<PageResult<PartnerBooking>> =
        ApiResponse.success(partnerBookingApiFacade.findBookings(partner.id, keyword, status, page, size))

    /** 우리 회사 부킹 상세를 조회한다 */
    @Operation(summary = "내 부킹 상세", description = "다른 회사의 부킹이거나 없으면 404(R0017)이다. 이력에 처리한 관리자는 없다.")
    @Authorize(types = [MemberType.PARTNER], permissions = [Permission.READ])
    @GetMapping("/bookings/{bookingId}")
    fun findBooking(@CurrentMember partner: MemberPrincipal, @PathVariable bookingId: UUID): ApiResponse<PartnerBookingDetail> =
        ApiResponse.success(partnerBookingApiFacade.findBooking(partner.id, bookingId))

    /** 우리 회사의 가부킹 신청을 취소한다 */
    @Operation(summary = "부킹 취소", description = "가부킹 신청만 취소할 수 있다(아니면 400 R0004). 다른 회사의 부킹이거나 없으면 404(R0017)이다.")
    @Authorize(types = [MemberType.PARTNER], permissions = [Permission.WRITE])
    @DeleteMapping("/bookings/{bookingId}")
    fun cancel(@CurrentMember partner: MemberPrincipal, @PathVariable bookingId: UUID): ApiResponse<Unit?> {
        partnerBookingApiFacade.cancel(partner.id, bookingId)

        return ApiResponse.success()
    }
}
