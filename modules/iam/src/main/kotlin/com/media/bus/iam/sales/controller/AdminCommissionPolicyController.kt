package com.media.bus.iam.sales.controller

import com.media.bus.common.web.response.ApiResponse
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.contract.security.annotation.Authorize
import com.media.bus.contract.security.annotation.CurrentMember
import com.media.bus.iam.sales.dto.*
import com.media.bus.iam.sales.entity.enums.SellerType
import com.media.bus.iam.sales.facade.AdminCommissionPolicyFacade
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.*
import java.time.LocalDate
import java.util.*

/** 수수료 요율표·할증 자치구·대행사 요율 판 관리 컨트롤러 */
@Tag(
    name = "어드민 수수료 요율 관리",
    description = "판매자 유형별 요율표, 할증 자치구 목록, 대행사 요율을 적용 시작일 판으로 쌓는다. " +
        "조회는 ADMIN_MASTER/ADMIN_DEVELOPER + MANAGE, 등록은 ADMIN_MASTER + MANAGE.",
)
@RestController
@Authorize(types = [MemberType.ADMIN_MASTER, MemberType.ADMIN_DEVELOPER], permissions = [Permission.MANAGE])
@RequestMapping("/api/v1/admin/commission")
class AdminCommissionPolicyController(
    private val adminCommissionPolicyFacade: AdminCommissionPolicyFacade,
) {

    /** 요율표 판을 최신 적용 순으로 조회한다 */
    @Operation(summary = "요율표 판 목록", description = "sellerType(SALARIED | INCENTIVE)으로 거를 수 있다. 시작일·등록 순번 내림차순.")
    @GetMapping("/rate-table")
    fun findRateTables(@RequestParam(required = false) sellerType: SellerType?): ApiResponse<List<CommissionRateTableResponse>> =
        ApiResponse.success(adminCommissionPolicyFacade.findRateTables(sellerType))

    /** 기준일에 적용되는 요율표와 할증 자치구 목록을 조회한다 */
    @Operation(summary = "기준일 적용 요율 조회", description = "date(yyyy-MM-dd)를 생략하면 오늘(한국 날짜). 판이 없는 칸은 null이다.")
    @GetMapping("/rate-table/effective")
    fun findEffective(
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) date: LocalDate?,
    ): ApiResponse<EffectiveCommissionPolicyResponse> =
        ApiResponse.success(adminCommissionPolicyFacade.findEffective(date))

    /** 요율표 판을 등록한다 */
    @Operation(
        summary = "요율표 판 등록",
        description = "시작일은 이번 달 1일(한국 날짜) 이후. 급여형은 lowTierCount·lowTierRate·premiumCountsTowardTier가 필수이고 " +
            "인센티브형은 셋 모두 비운다. 같은 시작일로 다시 등록하면 등록 순번(revision)이 큰 판, 즉 나중에 등록한 판이 쓰인다.",
    )
    @Authorize(types = [MemberType.ADMIN_MASTER], permissions = [Permission.MANAGE])
    @PostMapping("/rate-table")
    @ResponseStatus(HttpStatus.CREATED)
    fun createRateTable(
        @CurrentMember requester: MemberPrincipal,
        @RequestBody @Valid request: CreateCommissionRateTableRequest,
    ): ApiResponse<CommissionRateTableResponse> =
        ApiResponse.success(adminCommissionPolicyFacade.createRateTable(requester.id, request))

    /** 같은 시작일의 요율표·할증 자치구 판을 한 번에 등록한다 */
    @Operation(
        summary = "요율 판 묶음 등록",
        description = "incentive, salaried, premiumDistricts 중 하나 이상을 같은 시작일로 등록한다. 모두 저장되거나 하나도 저장되지 않는다. " +
            "칸 규칙은 단건 등록과 같다. 시작일은 이번 달 1일(한국 날짜) 이후. 셋 다 없으면 400 A0047. " +
            "premiumDistricts는 목록 전체이고 빈 목록이면 그날부터 할증 자치구가 없다.",
    )
    @Authorize(types = [MemberType.ADMIN_MASTER], permissions = [Permission.MANAGE])
    @PostMapping("/policy-versions")
    @ResponseStatus(HttpStatus.CREATED)
    fun createPolicyVersions(
        @CurrentMember requester: MemberPrincipal,
        @RequestBody @Valid request: CreateCommissionPolicyVersionsRequest,
    ): ApiResponse<CommissionPolicyVersionsResponse> =
        ApiResponse.success(adminCommissionPolicyFacade.createPolicyVersions(requester.id, request))

    /** 할증 자치구 목록 판을 최신 적용 순으로 조회한다 */
    @Operation(summary = "할증 자치구 판 목록")
    @GetMapping("/premium-district")
    fun findPremiumDistrictVersions(): ApiResponse<List<PremiumDistrictVersionResponse>> =
        ApiResponse.success(adminCommissionPolicyFacade.findPremiumDistrictVersions())

    /** 할증 자치구 목록 판을 등록한다 */
    @Operation(
        summary = "할증 자치구 판 등록",
        description = "목록 전체를 보낸다. 시작일은 이번 달 1일(한국 날짜) 이후. 같은 시작일로 다시 등록하면 나중에 등록한 판이 쓰인다.",
    )
    @Authorize(types = [MemberType.ADMIN_MASTER], permissions = [Permission.MANAGE])
    @PostMapping("/premium-district")
    @ResponseStatus(HttpStatus.CREATED)
    fun createPremiumDistrictVersion(
        @CurrentMember requester: MemberPrincipal,
        @RequestBody @Valid request: CreatePremiumDistrictVersionRequest,
    ): ApiResponse<PremiumDistrictVersionResponse> =
        ApiResponse.success(adminCommissionPolicyFacade.createPremiumDistrictVersion(requester.id, request))

    /** 대행사 요율 판을 최신 적용 순으로 조회한다 */
    @Operation(summary = "대행사 요율 판 목록")
    @GetMapping("/agency/{agencyId}/rate")
    fun findAgencyRates(@PathVariable agencyId: UUID): ApiResponse<List<SalesAgencyRateResponse>> =
        ApiResponse.success(adminCommissionPolicyFacade.findAgencyRates(agencyId))

    /** 대행사 요율 판을 등록한다 */
    @Operation(
        summary = "대행사 요율 판 등록",
        description = "시작일은 이번 달 1일(한국 날짜) 이후. 같은 시작일로 다시 등록하면 나중에 등록한 판이 쓰인다.",
    )
    @Authorize(types = [MemberType.ADMIN_MASTER], permissions = [Permission.MANAGE])
    @PostMapping("/agency/{agencyId}/rate")
    @ResponseStatus(HttpStatus.CREATED)
    fun createAgencyRate(
        @CurrentMember requester: MemberPrincipal,
        @PathVariable agencyId: UUID,
        @RequestBody @Valid request: CreateSalesAgencyRateRequest,
    ): ApiResponse<SalesAgencyRateResponse> =
        ApiResponse.success(adminCommissionPolicyFacade.createAgencyRate(requester.id, agencyId, request))
}
