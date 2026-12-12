package com.media.bus.iam.auth.controller

import com.media.bus.common.web.response.ApiResponse
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.contract.security.annotation.CurrentMember
import com.media.bus.iam.auth.dto.LoginRequest
import com.media.bus.iam.auth.service.AuthService
import com.media.bus.iam.auth.session.LoginSessionService
import com.media.bus.iam.support.ClientIpResolver
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import org.springframework.web.bind.annotation.*

/** 관리자 사이트 전용 인증 API */
@Tag(name = "관리자 인증 API", description = "관리자 사이트 로그인·로그아웃")
@RestController
@RequestMapping("/api/v1/auth/admin")
class AdminAuthController(
    private val authService: AuthService,
    private val loginSessionService: LoginSessionService,
) {

    /** 관리자 로그인. 관리자 계정이 아니면 403. */
    @Operation(summary = "관리자 로그인", description = "관리자 계정만 로그인할 수 있습니다. 로그인 세션은 관리자 전용 HttpOnly Cookie로 전달됩니다.")
    @PostMapping("/login")
    fun login(
        @RequestBody @Valid request: LoginRequest,
        httpRequest: HttpServletRequest,
    ): ApiResponse<Unit?> {
        loginSessionService.start(httpRequest, authService.login(request, LoginSite.ADMIN, ClientIpResolver.resolve(httpRequest)))
        return ApiResponse.success()
    }

    /** 비활성화(INACTIVE)된 관리자 계정 재활성화. */
    @Operation(summary = "관리자 계정 재활성화", description = "본인이 비활성화한 관리자 계정을 다시 활성화하고 로그인합니다.")
    @PostMapping("/reactivate")
    fun reactivate(
        @RequestBody @Valid request: LoginRequest,
        httpRequest: HttpServletRequest,
    ): ApiResponse<Unit?> {
        loginSessionService.start(httpRequest, authService.reactivate(request, LoginSite.ADMIN, ClientIpResolver.resolve(httpRequest)))
        return ApiResponse.success()
    }

    /** 관리자 로그아웃. 현재 관리자 세션만 끝낸다. */
    @Operation(summary = "관리자 로그아웃", description = "현재 관리자 세션을 끝내고 Cookie를 만료시킵니다.")
    @PostMapping("/logout")
    fun logout(@CurrentMember member: MemberPrincipal, httpRequest: HttpServletRequest): ApiResponse<Unit?> {
        loginSessionService.end(httpRequest, member)
        return ApiResponse.success()
    }
}
