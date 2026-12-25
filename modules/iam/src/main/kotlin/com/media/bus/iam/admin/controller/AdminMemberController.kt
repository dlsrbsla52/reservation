package com.media.bus.iam.admin.controller

import com.media.bus.common.web.response.ApiResponse
import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.contract.entity.member.MemberCategory
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.contract.security.annotation.CurrentMember
import com.media.bus.iam.admin.dto.*
import com.media.bus.iam.admin.facade.AdminMemberFacade
import com.media.bus.iam.admin.facade.MemberSearchFacade
import com.media.bus.iam.member.dto.MemberSearchCondition
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import com.media.bus.iam.support.MasterOnly
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.*
import java.time.OffsetDateTime
import java.util.*

/** 어드민 사이트 전용 멤버 관리 컨트롤러 */
@Tag(name = "어드민 멤버 관리 API", description = "어드민 사이트 전용 멤버 생성 API. ADMIN_MASTER + MANAGE 권한 필요.")
@RestController
@RequestMapping("/api/v1/admin")
@MasterOnly
class AdminMemberController(
    private val adminMemberFacade: AdminMemberFacade,
    private val memberSearchFacade: MemberSearchFacade,
) {

    /** 어드민 멤버 생성. */
    @Operation(
        summary = "어드민 멤버 생성",
        description = "어드민 사이트에서 새 어드민 계정을 생성합니다. ADMIN_MASTER + MANAGE 권한 필요. 요청한 관리자가 활성 상태가 아니면 403 A0069입니다.",
    )
    @PostMapping("/members")
    @ResponseStatus(HttpStatus.CREATED)
    fun createAdminMember(
        @CurrentMember requester: MemberPrincipal,
        @RequestBody @Valid request: CreateAdminMemberRequest,
    ): ApiResponse<AdminMemberResponse> =
        ApiResponse.success(adminMemberFacade.createAdminMember(requester.id, request))

    /** 전체 회원 목록을 페이지네이션으로 조회한다. */
    @Operation(summary = "회원 목록 조회", description = "전체 회원 목록을 페이지네이션으로 조회합니다.")
    @GetMapping("/members")
    fun findAllMembers(
        @CurrentMember requester: MemberPrincipal,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "20") size: Int,
    ): ApiResponse<PageResult<AdminMemberListResponse>> =
        ApiResponse.success(adminMemberFacade.findAllMembers(requester.id, page, size))

    /** 키워드로 회원을 검색한다. `/members/{memberId}` 보다 먼저 매핑되도록 선언한다. */
    @Operation(summary = "회원 검색", description = "로그인 아이디, 이메일, 이름으로 회원을 검색합니다.")
    @GetMapping("/members/search")
    fun searchMembers(@CurrentMember requester: MemberPrincipal, @RequestParam keyword: String): ApiResponse<List<AdminMemberListResponse>> =
        ApiResponse.success(adminMemberFacade.searchMembers(requester.id, keyword))

    /** 어드민 회원을 조건으로 검색한다. */
    @Operation(
        summary = "어드민 회원 조건 검색",
        description = "키워드/상태/유형/가입일 범위로 어드민(ADMIN_*) 회원을 페이지 조회합니다. ADMIN_MASTER + MANAGE 권한 필요.",
    )
    @GetMapping("/admins/search")
    fun searchAdminMembers(
        @CurrentMember requester: MemberPrincipal,
        @RequestParam(required = false) keyword: String?,
        @RequestParam(required = false) status: MemberStatus?,
        @RequestParam(required = false) type: MemberType?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) createdFrom: OffsetDateTime?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) createdTo: OffsetDateTime?,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "20") size: Int,
    ): ApiResponse<PageResult<MemberSearchResponse>> {
        val condition = MemberSearchCondition(
            keyword = keyword,
            status = status,
            type = type,
            createdFrom = createdFrom,
            createdTo = createdTo,
            page = page,
            size = size,
        )

        return ApiResponse.success(memberSearchFacade.search(requester.id, condition, setOf(MemberCategory.ADMIN)))
    }

    /** 회원 상세 정보를 조회한다 (역할 및 권한 포함). */
    @Operation(summary = "회원 상세 조회", description = "특정 회원의 상세 정보를 역할 및 권한과 함께 조회합니다.")
    @GetMapping("/members/{memberId}")
    fun findMemberDetail(@CurrentMember requester: MemberPrincipal, @PathVariable memberId: UUID): ApiResponse<AdminMemberDetailResponse> =
        ApiResponse.success(adminMemberFacade.findMemberDetail(requester.id, memberId))

    /** 회원 계정을 정지한다. 사유를 필수로 입력받는다. */
    @Operation(
        summary = "회원 정지",
        description = "대상 회원의 계정을 정지합니다. 정지 사유를 필수로 입력해야 합니다. 이미 정지된 회원이면 200이고 남은 세션만 다시 끊습니다. " +
            "마지막 활성 최고 관리자는 정지할 수 없습니다(409 A0067). 요청한 관리자가 활성 상태가 아니면 403 A0069입니다.",
    )
    @PutMapping("/members/{memberId}/suspend")
    fun suspendMember(
        @CurrentMember requester: MemberPrincipal,
        @PathVariable memberId: UUID,
        @RequestBody @Valid request: SuspendMemberRequest,
    ): ApiResponse<Unit?> {
        adminMemberFacade.suspendMember(requester.id, memberId, request.reason)

        return ApiResponse.successWithMessage("회원 계정이 정지되었습니다.")
    }

    /** 정지된 회원의 계정을 해제한다. 해제 사유를 필수로 입력받는다. */
    @Operation(
        summary = "회원 정지 해제",
        description = "정지된 회원의 계정을 다시 활성화합니다. 해제 사유를 필수로 입력해야 합니다. " +
            "본인의 정지는 해제할 수 없습니다(400 A0068). 요청한 관리자가 활성 상태가 아니면 403 A0069입니다.",
    )
    @PutMapping("/members/{memberId}/unsuspend")
    fun unsuspendMember(
        @CurrentMember requester: MemberPrincipal,
        @PathVariable memberId: UUID,
        @RequestBody @Valid request: UnsuspendMemberRequest,
    ): ApiResponse<Unit?> {
        adminMemberFacade.unsuspendMember(requester.id, memberId, request.reason)

        return ApiResponse.successWithMessage("회원 계정 정지가 해제되었습니다.")
    }

    /** 회원을 모든 기기에서 로그아웃시킨다. */
    @Operation(
        summary = "회원 강제 로그아웃",
        description = "대상 회원을 모든 기기에서 바로 로그아웃시킵니다. 계정은 정지되지 않습니다. 요청한 관리자가 활성 상태가 아니면 403 A0069입니다.",
    )
    @PostMapping("/members/{memberId}/logout")
    fun forceLogout(@CurrentMember requester: MemberPrincipal, @PathVariable memberId: UUID): ApiResponse<Unit?> {
        adminMemberFacade.forceLogout(requester.id, memberId)

        return ApiResponse.successWithMessage("모든 기기에서 로그아웃되었습니다.")
    }

    /** 회원의 비밀번호를 임시 비밀번호로 초기화한다. */
    @Operation(
        summary = "회원 비밀번호 초기화",
        description = "모든 세션을 끝내고 다음 로그인 때 비밀번호를 바꾸게 합니다. 정지 상태는 풀리지 않습니다. 본인(A0064)과 탈퇴 회원(A0013)은 거절됩니다. " +
            "요청한 관리자가 활성 상태가 아니면 403 A0069입니다.",
    )
    @PostMapping("/members/{memberId}/temporary-password")
    fun resetPassword(
        @CurrentMember requester: MemberPrincipal,
        @PathVariable memberId: UUID,
        @RequestBody @Valid request: ResetMemberPasswordRequest,
    ): ApiResponse<Unit?> {
        adminMemberFacade.resetPassword(requester.id, memberId, request.password)

        return ApiResponse.successWithMessage("비밀번호가 초기화되었습니다.")
    }

    /** 특정 회원의 상태 변경 이력을 조회한다. */
    @Operation(summary = "회원 상태 변경 이력 조회", description = "특정 회원의 정지/해제 이력을 최신순으로 조회합니다.")
    @GetMapping("/members/{memberId}/status-history")
    fun findMemberStatusHistory(@PathVariable memberId: UUID): ApiResponse<List<MemberStatusHistoryResponse>> =
        ApiResponse.success(adminMemberFacade.findMemberStatusHistory(memberId))
}
