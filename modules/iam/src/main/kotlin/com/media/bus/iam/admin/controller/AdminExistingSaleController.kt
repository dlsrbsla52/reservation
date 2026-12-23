package com.media.bus.iam.admin.controller

import com.media.bus.common.web.response.ApiResponse
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.contract.security.annotation.Authorize
import com.media.bus.contract.security.annotation.CurrentMember
import com.media.bus.iam.admin.dto.ExistingSaleRequest
import com.media.bus.iam.admin.dto.ExistingSaleResponse
import com.media.bus.iam.admin.facade.AdminExistingSaleFacade
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/** 기존 판매분 미리보기·넣기 컨트롤러 */
@Tag(
    name = "어드민 기존 판매분",
    description = "관리자 사이트 전용. ADMIN_MASTER/ADMIN_DEVELOPER + MANAGE 권한 필요. 판매 목록의 줄을 현재 등급표에서 찾아 0원 계약으로 넣는다.",
)
@RestController
@Authorize(types = [MemberType.ADMIN_MASTER, MemberType.ADMIN_DEVELOPER], permissions = [Permission.MANAGE])
@RequestMapping("/api/v1/admin/contract/existing-sales")
class AdminExistingSaleController(
    private val facade: AdminExistingSaleFacade,
) {

    @Operation(
        summary = "기존 판매분 미리보기",
        description = "아무것도 저장하지 않고 줄마다 결과(READY 등)를 요청 순서대로 준다. 한 번에 1~1,000줄(00260).",
    )
    @PostMapping("/preview")
    fun preview(@RequestBody @Valid request: ExistingSaleRequest): ApiResponse<ExistingSaleResponse> =
        ApiResponse.success(facade.preview(request.rows))

    @Operation(
        summary = "기존 판매분 넣기",
        description = "넣을 수 있는 줄만 넣는 날 0시부터 종료일 23:59:59까지의 0원 계약으로 넣는다. 겹치는 계약이 있으면 ALREADY_SOLD이고 " +
            "부킹이 잡힌 정류장도 넣고 hasActiveBooking을 켠다. 이름이 다른 줄은 confirmed를 켜야 넣는다. 한 번에 1~1,000줄(00260).",
    )
    @PostMapping
    fun importAll(
        @CurrentMember principal: MemberPrincipal,
        @RequestBody @Valid request: ExistingSaleRequest,
    ): ApiResponse<ExistingSaleResponse> = ApiResponse.success(facade.importAll(principal.id, request.rows))
}
