package com.media.bus.iam.admin.controller

import com.media.bus.common.web.response.ApiResponse
import com.media.bus.common.web.wrapper.PageResult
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

/** 관리자 공지사항 관리 */
@Tag(name = "어드민 공지사항", description = "홈페이지 공지사항 관리. ADMIN_MASTER/ADMIN_DEVELOPER + MANAGE")
@RestController
@ManagersOnly
@RequestMapping("/api/v1/admin/content/notice")
class AdminNoticeController(
    private val adminContentFacade: AdminContentFacade,
) {

    @Operation(summary = "공지사항 목록", description = "숨긴 글을 포함한다. searchType은 TITLE(기본)·BODY.")
    @GetMapping
    fun list(
        @RequestParam(required = false) keyword: String?,
        @RequestParam(required = false) searchType: String?,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "20") size: Int,
    ): ApiResponse<PageResult<AdminNoticeSummary>> = ApiResponse.success(adminContentFacade.getNotices(keyword, searchType, page, size))

    @Operation(summary = "공지사항 상세", description = "조회수를 올리지 않는다.")
    @GetMapping("/{id}")
    fun get(@PathVariable id: UUID): ApiResponse<AdminNotice> = ApiResponse.success(adminContentFacade.getNotice(id))

    @Operation(summary = "공지사항 등록")
    @PostMapping
    fun create(@CurrentMember member: MemberPrincipal, @RequestBody @Valid request: AdminNoticeRequest): ApiResponse<AdminNotice> =
        ApiResponse.success(adminContentFacade.createNotice(member.id, request))

    @Operation(summary = "공지사항 수정", description = "목록에서 빠진 이미지는 저장소에서 지운다.")
    @PutMapping("/{id}")
    fun update(
        @CurrentMember member: MemberPrincipal,
        @PathVariable id: UUID,
        @RequestBody @Valid request: AdminNoticeRequest,
    ): ApiResponse<AdminNotice> = ApiResponse.success(adminContentFacade.updateNotice(member.id, id, request))

    @Operation(summary = "공지사항 삭제")
    @DeleteMapping("/{id}")
    fun delete(@CurrentMember member: MemberPrincipal, @PathVariable id: UUID): ApiResponse<Unit?> =
        ApiResponse.successWith { adminContentFacade.deleteNotice(member.id, id) }
}
