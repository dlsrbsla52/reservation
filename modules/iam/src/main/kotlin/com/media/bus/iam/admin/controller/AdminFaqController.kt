package com.media.bus.iam.admin.controller

import com.media.bus.common.web.response.ApiResponse
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.contract.security.annotation.CurrentMember
import com.media.bus.iam.admin.facade.AdminContentFacade
import com.media.bus.iam.port.dto.content.*
import com.media.bus.iam.support.ManagersOnly
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.web.bind.annotation.*
import java.util.*

/** 관리자 FAQ 관리 */
@Tag(name = "어드민 FAQ", description = "홈페이지 FAQ 관리. ADMIN_MASTER/ADMIN_DEVELOPER + MANAGE")
@RestController
@ManagersOnly
@RequestMapping("/api/v1/admin/content/faq")
class AdminFaqController(
    private val adminContentFacade: AdminContentFacade,
) {

    @Operation(summary = "FAQ 전체", description = "숨긴 항목을 포함해 정렬 순서대로 조회한다.")
    @GetMapping
    fun list(): ApiResponse<List<AdminFaq>> = ApiResponse.success(adminContentFacade.getFaqs())

    @Operation(summary = "FAQ 등록", description = "목록 맨 뒤에 추가한다.")
    @PostMapping
    fun create(@CurrentMember member: MemberPrincipal, @RequestBody @Valid request: AdminFaqRequest): ApiResponse<AdminFaq> =
        ApiResponse.success(adminContentFacade.createFaq(member.id, request))

    @Operation(summary = "FAQ 수정")
    @PutMapping("/{id}")
    fun update(
        @CurrentMember member: MemberPrincipal,
        @PathVariable id: UUID,
        @RequestBody @Valid request: AdminFaqRequest,
    ): ApiResponse<AdminFaq> = ApiResponse.success(adminContentFacade.updateFaq(member.id, id, request))

    @Operation(summary = "FAQ 삭제")
    @DeleteMapping("/{id}")
    fun delete(@CurrentMember member: MemberPrincipal, @PathVariable id: UUID): ApiResponse<Unit?> =
        ApiResponse.successWith { adminContentFacade.deleteFaq(member.id, id) }

    @Operation(summary = "FAQ 순서 변경", description = "화면에 보일 순서대로 전체 ID를 보낸다.")
    @PutMapping("/order")
    fun reorder(@CurrentMember member: MemberPrincipal, @RequestBody @Valid request: AdminSortOrderRequest): ApiResponse<Unit?> =
        ApiResponse.successWith { adminContentFacade.reorderFaqs(member.id, request.ids) }
}
