package com.media.bus.iam.admin.controller

import com.media.bus.common.web.response.ApiResponse
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.contract.security.annotation.Authorize
import com.media.bus.contract.security.annotation.CurrentMember
import com.media.bus.iam.admin.dto.ContractPricingPolicyResponse
import com.media.bus.iam.admin.dto.CreateContractPricingPolicyRequest
import com.media.bus.iam.admin.facade.AdminContractPricingFacade
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.web.bind.annotation.*
import java.util.*

/** `ReservationAdminPort`로 계약 판매 조건(할인 구간·기간 보너스·단기 할증·해지 조건) 판을 관리한다. */
@Tag(name = "어드민 계약 판매 조건", description = "관리자 사이트 전용. ADMIN_MASTER + MANAGE 권한 필요. 적용 시작일 이력으로 관리한다.")
@RestController
@Authorize(types = [MemberType.ADMIN_MASTER], permissions = [Permission.MANAGE])
@RequestMapping("/api/v1/admin/contract/pricing-policies")
class AdminContractPricingController(
    private val facade: AdminContractPricingFacade,
) {

    @Operation(summary = "판매 조건 판 목록", description = "적용 시작일이 늦은 순. 오늘(KST) 기준 상태(SCHEDULED·CURRENT·SUPERSEDED)를 함께 준다.")
    @GetMapping
    fun getPolicies(): ApiResponse<List<ContractPricingPolicyResponse>> = ApiResponse.success(facade.getPolicies())

    @Operation(
        summary = "판매 조건 판 등록",
        description = "내일(KST) 이후 적용할 새 판을 등록한다. 적용이 시작된 판은 고칠 수 없으니 바꾸려면 새 적용 시작일로 등록한다.",
    )
    @PostMapping
    fun createPolicy(
        @CurrentMember principal: MemberPrincipal,
        @RequestBody @Valid request: CreateContractPricingPolicyRequest,
    ): ApiResponse<ContractPricingPolicyResponse> = ApiResponse.success(facade.createPolicy(principal, request))

    @Operation(summary = "판매 조건 판 삭제", description = "적용 시작 전(SCHEDULED) 판만 지울 수 있다.")
    @DeleteMapping("/{policyId}")
    fun deletePolicy(
        @CurrentMember principal: MemberPrincipal,
        @PathVariable policyId: UUID,
    ): ApiResponse<Unit?> {
        facade.deletePolicy(principal, policyId)
        return ApiResponse.successWithMessage("판매 조건이 삭제되었습니다.")
    }
}
