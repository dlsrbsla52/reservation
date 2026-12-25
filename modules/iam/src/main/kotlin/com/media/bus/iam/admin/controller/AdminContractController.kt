package com.media.bus.iam.admin.controller

import com.media.bus.common.web.response.ApiResponse
import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.contract.entity.member.MemberCategory
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.contract.security.annotation.Authorize
import com.media.bus.contract.security.annotation.CurrentMember
import com.media.bus.iam.admin.dto.*
import com.media.bus.iam.admin.facade.AdminBusinessContractFacade
import com.media.bus.iam.support.ManagersOnly
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.web.bind.annotation.*
import java.time.OffsetDateTime
import java.util.*

/** IAM 어드민에서 `ContractAdminPort`(reservation 모듈)를 통해 계약을 관리한다. */
@Tag(name = "어드민 계약 관리", description = "어드민 사이트 전용 계약 생성 및 조회 API")
@RestController
@ManagersOnly
@RequestMapping("/api/v1/admin/contract")
class AdminContractController(
    private val facade: AdminBusinessContractFacade,
) {

    @Operation(
        summary = "전체 계약 검색",
        description = "keyword가 100자를 넘으면 400(C0005), contractStartFrom이 contractStartTo보다 늦으면 400(C0006)이다. page와 size는 허용 범위로 맞춘다.",
    )
    @GetMapping
    fun searchContracts(
        @RequestParam(required = false) memberId: UUID?,
        @RequestParam(required = false) stopId: UUID?,
        @RequestParam(required = false) status: String?,
        @RequestParam(required = false) keyword: String?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
        contractStartFrom: OffsetDateTime?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
        contractStartTo: OffsetDateTime?,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "20") size: Int,
    ): ApiResponse<PageResult<AdminBusinessContractResponse>> =
        ApiResponse.success(
            facade.searchContracts(
                memberId,
                stopId,
                status,
                keyword,
                contractStartFrom,
                contractStartTo,
                page,
                size,
            ),
        )

    @Operation(summary = "계약 생성")
    @Authorize(categories = [MemberCategory.ADMIN], permissions = [Permission.WRITE])
    @PostMapping
    fun createContract(
        @CurrentMember principal: MemberPrincipal,
        @RequestBody @Valid request: CreateAdminContractRequest,
    ): ApiResponse<AdminContractResponse> = ApiResponse.success(facade.createContract(principal, request))

    @Operation(summary = "계약 상태 변경")
    @Authorize(categories = [MemberCategory.ADMIN], permissions = [Permission.WRITE])
    @PutMapping("/{contractId}/status")
    fun updateContractStatus(
        @CurrentMember principal: MemberPrincipal,
        @PathVariable contractId: UUID,
        @RequestBody @Valid request: UpdateContractStatusRequest,
    ): ApiResponse<Unit?> {
        facade.updateContractStatus(principal, contractId, request)

        return ApiResponse.successWithMessage("계약 상태가 변경되었습니다.")
    }

    @Operation(summary = "계약 납부 상태 변경")
    @Authorize(categories = [MemberCategory.ADMIN], permissions = [Permission.WRITE])
    @PutMapping("/{contractId}/payment-status")
    fun updateContractPaymentStatus(
        @CurrentMember principal: MemberPrincipal,
        @PathVariable contractId: UUID,
        @RequestBody @Valid request: UpdateContractPaymentStatusRequest,
    ): ApiResponse<Unit?> {
        facade.updateContractPaymentStatus(principal, contractId, request)

        return ApiResponse.successWithMessage("계약 납부 상태가 변경되었습니다.")
    }

    @Operation(summary = "매니저 계약 목록 조회")
    @GetMapping("/member/{memberId}")
    fun getMemberContracts(
        @CurrentMember principal: MemberPrincipal,
        @PathVariable memberId: UUID,
        @Parameter(description = "0-base 페이지 번호") @RequestParam(defaultValue = "0") page: Int,
        @Parameter(description = "페이지 크기") @RequestParam(defaultValue = "20") size: Int,
    ): ApiResponse<AdminMemberContractListResponse> =
        ApiResponse.success(facade.getContractByMemberId(principal.id, memberId, page, size))

    @Operation(summary = "계약 상세 조회")
    @GetMapping("/{contractId}")
    fun getContractDetail(
        @PathVariable contractId: UUID,
    ): ApiResponse<AdminBusinessContractResponse> = ApiResponse.success(facade.getContractDetail(contractId))
}
