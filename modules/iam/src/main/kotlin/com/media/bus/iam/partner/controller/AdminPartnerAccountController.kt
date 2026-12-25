package com.media.bus.iam.partner.controller

import com.media.bus.common.web.response.ApiResponse
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.contract.security.annotation.CurrentMember
import com.media.bus.iam.admin.dto.SuspendMemberRequest
import com.media.bus.iam.admin.dto.UnsuspendMemberRequest
import com.media.bus.iam.partner.dto.CreatePartnerAccountRequest
import com.media.bus.iam.partner.dto.PartnerAccount
import com.media.bus.iam.partner.dto.ReissuePartnerPasswordRequest
import com.media.bus.iam.partner.facade.PartnerAccountFacade
import com.media.bus.iam.support.ManagersOnly
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.web.bind.annotation.*
import java.util.*

/** 파트너 회사의 로그인 계정 관리 컨트롤러 */
@Tag(
    name = "어드민 파트너 계정 관리",
    description = "파트너 회사의 로그인 계정 만들기·임시 비밀번호·정지·로그아웃. ADMIN_MASTER/ADMIN_DEVELOPER + MANAGE 권한 필요.",
)
@RestController
@ManagersOnly
@RequestMapping("/api/v1/admin/sales/agency/{agencyId}/accounts")
class AdminPartnerAccountController(
    private val partnerAccountFacade: PartnerAccountFacade,
) {

    /** 회사의 파트너 계정 목록을 조회한다 */
    @Operation(summary = "파트너 계정 목록 조회", description = "회사에 연결된 계정을 만든 순서로 돌려준다. 이메일과 전화번호가 나오므로 건수만 감사 기록한다.")
    @GetMapping
    fun findAccounts(@CurrentMember requester: MemberPrincipal, @PathVariable agencyId: UUID): ApiResponse<List<PartnerAccount>> =
        ApiResponse.success(partnerAccountFacade.findAccounts(requester.id, agencyId))

    /** 파트너 계정을 만든다 */
    @Operation(
        summary = "파트너 계정 만들기",
        description = "첫 로그인 뒤 비밀번호를 바꾸기 전까지는 비밀번호 변경만 할 수 있다. 응답에 비밀번호는 없다. " +
            "요청한 관리자가 활성 상태가 아니면 403 A0069다.",
    )
    @PostMapping
    fun createAccount(
        @CurrentMember requester: MemberPrincipal,
        @PathVariable agencyId: UUID,
        @RequestBody @Valid request: CreatePartnerAccountRequest,
    ): ApiResponse<PartnerAccount> =
        ApiResponse.success(partnerAccountFacade.create(requester.id, agencyId, request))

    /** 임시 비밀번호를 다시 발급한다 */
    @Operation(
        summary = "임시 비밀번호 다시 발급",
        description = "모든 세션을 끝내고 다음 로그인 때 비밀번호를 바꾸게 한다. 정지 상태는 풀리지 않는다. " +
            "요청한 관리자가 활성 상태가 아니면 403 A0069다.",
    )
    @PostMapping("/{memberId}/temporary-password")
    fun reissuePassword(
        @CurrentMember requester: MemberPrincipal,
        @PathVariable agencyId: UUID,
        @PathVariable memberId: UUID,
        @RequestBody @Valid request: ReissuePartnerPasswordRequest,
    ): ApiResponse<Unit?> {
        partnerAccountFacade.reissuePassword(requester.id, agencyId, memberId, request.password)

        return ApiResponse.success()
    }

    /** 파트너 계정을 정지한다 */
    @Operation(
        summary = "파트너 계정 정지",
        description = "정지하면 모든 세션이 끝난다. 이미 정지된 계정이면 200이고 남은 세션만 다시 끊는다. " +
            "이 회사의 파트너 계정이 아니면 A0051, 요청한 관리자가 활성 상태가 아니면 403 A0069다.",
    )
    @PutMapping("/{memberId}/suspend")
    fun suspend(
        @CurrentMember requester: MemberPrincipal,
        @PathVariable agencyId: UUID,
        @PathVariable memberId: UUID,
        @RequestBody @Valid request: SuspendMemberRequest,
    ): ApiResponse<Unit?> {
        partnerAccountFacade.suspend(requester.id, agencyId, memberId, request.reason)

        return ApiResponse.success()
    }

    /** 파트너 계정의 정지를 해제한다 */
    @Operation(
        summary = "파트너 계정 정지 해제",
        description = "이 회사의 파트너 계정이 아니면 A0051, 요청한 관리자가 활성 상태가 아니면 403 A0069다.",
    )
    @PutMapping("/{memberId}/unsuspend")
    fun unsuspend(
        @CurrentMember requester: MemberPrincipal,
        @PathVariable agencyId: UUID,
        @PathVariable memberId: UUID,
        @RequestBody @Valid request: UnsuspendMemberRequest,
    ): ApiResponse<Unit?> {
        partnerAccountFacade.unsuspend(requester.id, agencyId, memberId, request.reason)

        return ApiResponse.success()
    }

    /** 파트너 계정을 모든 기기에서 로그아웃시킨다 */
    @Operation(
        summary = "파트너 계정 강제 로그아웃",
        description = "계정은 정지되지 않는다. 이 회사의 파트너 계정이 아니면 A0051, 요청한 관리자가 활성 상태가 아니면 403 A0069다.",
    )
    @PostMapping("/{memberId}/logout")
    fun logout(
        @CurrentMember requester: MemberPrincipal,
        @PathVariable agencyId: UUID,
        @PathVariable memberId: UUID,
    ): ApiResponse<Unit?> {
        partnerAccountFacade.logout(requester.id, agencyId, memberId)

        return ApiResponse.success()
    }
}
