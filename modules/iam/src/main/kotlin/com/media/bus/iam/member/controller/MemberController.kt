package com.media.bus.iam.member.controller

import com.media.bus.common.web.response.ApiResponse
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.contract.security.annotation.Authorize
import com.media.bus.contract.security.annotation.CurrentMember
import com.media.bus.iam.member.dto.*
import com.media.bus.iam.member.facade.MemberFacade
import com.media.bus.iam.member.guard.LoginIdLookupRateLimiter
import com.media.bus.iam.member.service.MemberService
import com.media.bus.iam.support.ClientIpResolver
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import org.springframework.web.bind.annotation.*

@Tag(name = "유저(Member) API", description = "External 전용 회원조회, 회원 수정 등 회원 관련 API")
@RestController
@RequestMapping("/api/v1/member")
class MemberController(
    private val memberService: MemberService,
    private val memberFacade: MemberFacade,
    private val loginIdLookupRateLimiter: LoginIdLookupRateLimiter,
) {

    /** 현재 로그인한 회원 본인 정보 조회. */
    @Authorize
    @Operation(summary = "내 정보 조회", description = "로그인한 본인의 회원 정보를 조회합니다.")
    @GetMapping("/me")
    fun me(@CurrentMember member: MemberPrincipal): ApiResponse<MemberResponse> =
        ApiResponse.success(memberService.findByMemberId(member.id.toString()))

    /** 이름으로 아이디 찾기 */
    @Operation(
        summary = "아이디 찾기",
        description = "회원 이름과 전화번호 또는 email로 로그인 아이디를 찾습니다. 로그인 없이 호출하는 공개 API라 로그인 아이디만 돌려줍니다.",
    )
    @PostMapping("/find/me")
    fun findMe(@RequestBody @Valid request: FindMeRequest, servletRequest: HttpServletRequest): ApiResponse<FindLoginIdResponse> {
        loginIdLookupRateLimiter.check(ClientIpResolver.resolve(servletRequest), request)

        return ApiResponse.success(memberService.findMe(request))
    }

    /** 회원 정보 수정 2차 본인 인증 완료 후에만 호출 가능하다. */
    @Authorize
    @Operation(summary = "회원 정보 수정", description = "전화번호를 수정합니다. 이메일은 변경할 수 없어 지금과 다른 값을 보내면 400(A0030)입니다.")
    @PostMapping("/modify")
    fun modify(@CurrentMember member: MemberPrincipal, @RequestBody @Valid request: MemberModifyRequest): ApiResponse<Unit?> =
        ApiResponse.success(memberFacade.modify(member.id.toString(), request))

    /** 회원 탈퇴. */
    @Authorize
    @Operation(
        summary = "회원 탈퇴",
        description = "2차 본인 인증 완료 후 회원 탈퇴를 처리합니다. 마지막 활성 최고 관리자는 탈퇴할 수 없습니다(409 A0067).",
    )
    @DeleteMapping("/withdraw")
    fun withdraw(@CurrentMember member: MemberPrincipal): ApiResponse<Unit?> =
        ApiResponse.successWith { memberFacade.withdraw(member.id.toString()) }

    /** 계정 일시 비활성화. */
    @Authorize
    @Operation(
        summary = "계정 비활성화",
        description = "2차 본인 인증 완료 후 계정을 일시 비활성화 상태(INACTIVE)로 전환합니다. 마지막 활성 최고 관리자는 비활성화할 수 없습니다(409 A0067).",
    )
    @PostMapping("/deactivate")
    fun deactivate(
        @CurrentMember member: MemberPrincipal,
        @RequestBody(required = false) @Valid request: DeactivateRequest?,
    ): ApiResponse<Unit?> =
        ApiResponse.successWith { memberFacade.deactivate(member.id.toString(), request?.reason ?: "") }
}
