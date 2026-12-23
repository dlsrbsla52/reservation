package com.media.bus.iam.admin.controller

import com.media.bus.common.web.response.ApiResponse
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.contract.security.annotation.Authorize
import com.media.bus.contract.security.annotation.CurrentMember
import com.media.bus.iam.admin.dto.CreateGradePriceRequest
import com.media.bus.iam.admin.facade.AdminStopGradePriceFacade
import com.media.bus.iam.port.dto.stop.GradePrice
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.util.*

/** 등급별 월 단가 목록·등록·삭제 컨트롤러 */
@Tag(
    name = "어드민 등급별 단가",
    description = "관리자 사이트 전용. ADMIN_MASTER/ADMIN_DEVELOPER + MANAGE 권한 필요. 고치지 않고 적용 시작일로 쌓는다.",
)
@RestController
@Authorize(types = [MemberType.ADMIN_MASTER, MemberType.ADMIN_DEVELOPER], permissions = [Permission.MANAGE])
@RequestMapping("/api/v1/admin/stop/grade-prices")
class AdminStopGradePriceController(
    private val facade: AdminStopGradePriceFacade,
) {

    @Operation(
        summary = "등급별 단가 목록",
        description = "모든 단가를 오늘(한국 날짜) 기준 상태와 함께 준다. 등급마다 적용 중(CURRENT)은 하나이고, 앞날은 SCHEDULED, 지난 것은 SUPERSEDED다.",
    )
    @GetMapping
    fun getGradePrices(): ApiResponse<List<GradePrice>> = ApiResponse.success(facade.getGradePrices())

    @Operation(
        summary = "등급별 단가 등록",
        description = "적용 시작일은 오늘(한국 날짜)부터, 금액은 0보다 큰 정수 원이다(400 00260). 같은 등급과 시작일이 있으면 409(S0028).",
    )
    @PostMapping
    fun createGradePrice(
        @CurrentMember principal: MemberPrincipal,
        @RequestBody @Valid request: CreateGradePriceRequest,
    ): ApiResponse<GradePrice> = ApiResponse.success(facade.createGradePrice(principal.id, request))

    @Operation(
        summary = "등급별 단가 삭제",
        description = "적용 시작일이 오늘 이후인 단가만 지운다. 어제 이전에 시작했으면 409(S0029), 없으면 404(S0030).",
    )
    @DeleteMapping("/{id}")
    fun deleteGradePrice(@CurrentMember principal: MemberPrincipal, @PathVariable id: UUID): ApiResponse<Unit?> {
        facade.deleteGradePrice(principal.id, id)

        return ApiResponse.successWithMessage("등급별 단가가 삭제되었습니다.")
    }
}
