package com.media.bus.iam.sales.controller

import com.media.bus.common.web.response.ApiResponse
import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.contract.security.annotation.Authorize
import com.media.bus.contract.security.annotation.CurrentMember
import com.media.bus.iam.sales.dto.*
import com.media.bus.iam.sales.entity.enums.SalesAgencyStatus
import com.media.bus.iam.sales.facade.AdminSalesFacade
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.*
import java.time.LocalDate
import java.util.*

/** 대행사 조직과 직원 판매자 유형 관리 컨트롤러 */
@Tag(
    name = "어드민 판매자 관리",
    description = "대행사(파트너사) 조직과 직원 판매자 유형(급여형·인센티브형) 적용 기간. ADMIN_MASTER/ADMIN_DEVELOPER + MANAGE 권한 필요.",
)
@RestController
@Authorize(types = [MemberType.ADMIN_MASTER, MemberType.ADMIN_DEVELOPER], permissions = [Permission.MANAGE])
@RequestMapping("/api/v1/admin/sales")
class AdminSalesController(
    private val adminSalesFacade: AdminSalesFacade,
) {

    /** 대행사 목록을 이름순으로 조회한다 */
    @Operation(summary = "대행사 목록 조회", description = "status(ACTIVE | INACTIVE)로 거를 수 있다. 생략하면 전체를 이름순으로 돌려준다.")
    @GetMapping("/agency")
    fun findAgencies(@RequestParam(required = false) status: SalesAgencyStatus?): ApiResponse<List<SalesAgencyResponse>> =
        ApiResponse.success(adminSalesFacade.findAgencies(status))

    /** 대행사 하나를 조회한다 */
    @Operation(summary = "대행사 조회")
    @GetMapping("/agency/{agencyId}")
    fun findAgency(@PathVariable agencyId: UUID): ApiResponse<SalesAgencyResponse> =
        ApiResponse.success(adminSalesFacade.findAgency(agencyId))

    /** 대행사를 등록한다 */
    @Operation(summary = "대행사 등록", description = "거래 중(ACTIVE)으로 시작한다. 이름은 중복될 수 없다.")
    @PostMapping("/agency")
    @ResponseStatus(HttpStatus.CREATED)
    fun createAgency(
        @CurrentMember requester: MemberPrincipal,
        @RequestBody @Valid request: CreateSalesAgencyRequest,
    ): ApiResponse<SalesAgencyResponse> =
        ApiResponse.success(adminSalesFacade.createAgency(requester.id, request))

    /** 대행사 이름과 거래 상태를 수정한다 */
    @Operation(summary = "대행사 수정", description = "이름과 거래 상태를 모두 보낸다.")
    @PutMapping("/agency/{agencyId}")
    fun updateAgency(
        @CurrentMember requester: MemberPrincipal,
        @PathVariable agencyId: UUID,
        @RequestBody @Valid request: UpdateSalesAgencyRequest,
    ): ApiResponse<SalesAgencyResponse> =
        ApiResponse.success(adminSalesFacade.updateAgency(requester.id, agencyId, request))

    /** 판매자 유형을 가질 수 있는 관리자 회원을 기준일 유형과 함께 페이지로 조회한다 */
    @Operation(
        summary = "판매자 목록 조회",
        description = "판매자 유형 기간을 넣을 수 있는 회원(활성 관리자)을 가입일 최신순으로 돌려준다. date(yyyy-MM-dd)를 생략하면 오늘(한국 날짜). " +
            "sellerType은 SALARIED | INCENTIVE | NONE(기준일에 유형 없음). keyword는 로그인 아이디·이메일·이름 부분 일치. " +
            "size는 1~100(기본 20). cancellablePeriodId는 지금 취소할 수 있는 마지막 기간이다.",
    )
    @GetMapping("/sellers")
    fun findSellers(
        @CurrentMember requester: MemberPrincipal,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) date: LocalDate?,
        @RequestParam(required = false) sellerType: SellerTypeFilter?,
        @RequestParam(required = false) keyword: String?,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "20") size: Int,
    ): ApiResponse<PageResult<SellerListResponse>> =
        ApiResponse.success(adminSalesFacade.findSellers(requester.id, date, sellerType, keyword, page, size))

    /** 직원의 판매자 유형 기간을 최근 시작일 순으로 조회한다 */
    @Operation(summary = "판매자 유형 기간 조회", description = "최근 시작일 순. 기간이 없으면 빈 목록이다.")
    @GetMapping("/seller/{memberId}/type")
    fun findSellerTypes(@PathVariable memberId: UUID): ApiResponse<List<SellerTypePeriodResponse>> =
        ApiResponse.success(adminSalesFacade.findSellerTypes(memberId))

    /** 직원의 판매자 유형 기간을 추가한다 */
    @Operation(
        summary = "판매자 유형 기간 추가",
        description = "활성 관리자 회원만 받는다. 시작일은 이번 달 1일(한국 날짜) 이후이고 마지막 기간의 시작일보다 뒤여야 한다. " +
            "끝나지 않은 이전 기간은 새 시작일 전날로 끝난다.",
    )
    @PostMapping("/seller/{memberId}/type")
    @ResponseStatus(HttpStatus.CREATED)
    fun addSellerType(
        @CurrentMember requester: MemberPrincipal,
        @PathVariable memberId: UUID,
        @RequestBody @Valid request: CreateSellerTypePeriodRequest,
    ): ApiResponse<SellerTypePeriodResponse> =
        ApiResponse.success(adminSalesFacade.addSellerType(requester.id, memberId, request))

    /** 직원의 마지막 판매자 유형 기간을 취소한다 */
    @Operation(
        summary = "판매자 유형 기간 취소",
        description = "그 회원의 마지막 기간이고 시작일이 이번 달 1일(한국 날짜) 이후일 때만 취소한다. " +
            "그 기간을 넣을 때 자동으로 끝났던 이전 기간은 종료일이 다시 비워진다.",
    )
    @DeleteMapping("/seller/{memberId}/type/{periodId}")
    fun cancelSellerType(
        @CurrentMember requester: MemberPrincipal,
        @PathVariable memberId: UUID,
        @PathVariable periodId: UUID,
    ): ApiResponse<SellerTypePeriodCancelResponse> =
        ApiResponse.success(adminSalesFacade.cancelSellerType(requester.id, memberId, periodId))
}
