package com.media.bus.iam.admin.controller

import com.media.bus.common.web.response.ApiResponse
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.annotation.Authorize
import com.media.bus.iam.admin.dto.AdminRegionResponse
import com.media.bus.iam.admin.facade.AdminRegionFacade
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/** 관리자 화면의 시도·시군구 선택용 지역 조회 컨트롤러 */
@Tag(
    name = "어드민 지역 조회",
    description = "행정안전부 법정동코드 기준 시도(2자리)·시군구(5자리, 일반구 제외). ADMIN_MASTER/ADMIN_DEVELOPER + MANAGE 권한 필요.",
)
@RestController
@Authorize(types = [MemberType.ADMIN_MASTER, MemberType.ADMIN_DEVELOPER], permissions = [Permission.MANAGE])
@RequestMapping("/api/v1/admin/regions")
class AdminRegionController(
    private val adminRegionFacade: AdminRegionFacade,
) {

    /** 사용 중인 시도·시군구를 코드순으로 조회한다 */
    @Operation(
        summary = "지역 목록 조회",
        description = "level(SIDO | SIGUNGU)과 parentCode(시도 2자리)로 거른다. 시도 목록은 level=SIDO, " +
            "한 시도의 시군구는 level=SIGUNGU&parentCode=11처럼 부른다. 형식이 다르면 400.",
    )
    @GetMapping
    fun findRegions(
        @RequestParam(required = false) level: String?,
        @RequestParam(required = false) parentCode: String?,
    ): ApiResponse<List<AdminRegionResponse>> = ApiResponse.success(adminRegionFacade.findRegions(level, parentCode))
}
