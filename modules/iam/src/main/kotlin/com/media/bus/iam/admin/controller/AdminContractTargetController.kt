package com.media.bus.iam.admin.controller

import com.media.bus.common.web.response.ApiResponse
import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.contract.security.annotation.Authorize
import com.media.bus.contract.security.annotation.CurrentMember
import com.media.bus.iam.admin.dto.ContractTarget
import com.media.bus.iam.admin.dto.CreateContractTargetRequest
import com.media.bus.iam.admin.dto.UpdateContractTargetRequest
import com.media.bus.iam.admin.facade.AdminContractTargetFacade
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.*
import java.util.*

/** 계약 대상(병원 등) 등록·검색·조회·수정 컨트롤러 */
@Tag(
    name = "어드민 계약 대상 관리",
    description = "가부킹을 승인할 때 고르는 계약 대상. 지우지 않고 사용 중지한다. ADMIN_MASTER/ADMIN_DEVELOPER + MANAGE.",
)
@RestController
@Authorize(types = [MemberType.ADMIN_MASTER, MemberType.ADMIN_DEVELOPER], permissions = [Permission.MANAGE])
@RequestMapping("/api/v1/admin/reservation/contract-targets")
class AdminContractTargetController(
    private val adminContractTargetFacade: AdminContractTargetFacade,
) {

    @Operation(
        summary = "계약 대상 목록",
        description = "keyword는 이름·주소(공백과 영문 대소문자 무시)·사업자등록번호(하이픈 무시)의 일부, status는 ACTIVE|INACTIVE(그 밖은 400). " +
            "최근 등록순이고 page는 0부터, size는 1~100으로 맞춘다.",
    )
    @GetMapping
    fun search(
        @RequestParam(required = false) keyword: String?,
        @RequestParam(required = false) status: String?,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "20") size: Int,
    ): ApiResponse<PageResult<ContractTarget>> = ApiResponse.success(adminContractTargetFacade.search(keyword, status, page, size))

    @Operation(summary = "계약 대상 상세", description = "사용 중지된 대상도 돌려준다. 없으면 R0018.")
    @GetMapping("/{id}")
    fun find(@PathVariable id: UUID): ApiResponse<ContractTarget> = ApiResponse.success(adminContractTargetFacade.find(id))

    @Operation(
        summary = "계약 대상 등록",
        description = "이름만 있으면 된다. 같은 이름·사업자등록번호가 있어도 새로 등록한다. 이름·주소는 줄바꿈과 앞뒤 공백을, 메모는 앞뒤 공백을 빼고 저장한다. " +
            "사업자등록번호는 비우거나 하이픈을 뺀 숫자 10자리여야 한다(그 밖은 400). 빈 문자열은 비운 것으로 본다.",
    )
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun create(
        @CurrentMember principal: MemberPrincipal,
        @RequestBody @Valid request: CreateContractTargetRequest,
    ): ApiResponse<ContractTarget> = ApiResponse.success(adminContractTargetFacade.create(principal.id, request))

    @Operation(
        summary = "계약 대상 수정",
        description = "모든 칸을 새 값으로 바꾼다(빠진 칸은 비운다). 사용 중지는 status를 INACTIVE로 바꾼다. 없으면 R0018.",
    )
    @PutMapping("/{id}")
    fun update(
        @CurrentMember principal: MemberPrincipal,
        @PathVariable id: UUID,
        @RequestBody @Valid request: UpdateContractTargetRequest,
    ): ApiResponse<ContractTarget> = ApiResponse.success(adminContractTargetFacade.update(principal.id, id, request))
}
