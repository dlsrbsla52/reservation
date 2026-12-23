package com.media.bus.iam.sales.zone.controller

import com.media.bus.common.web.response.ApiResponse
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.contract.security.annotation.Authorize
import com.media.bus.contract.security.annotation.CurrentMember
import com.media.bus.iam.sales.zone.dto.AddSalesZoneDistrictsRequest
import com.media.bus.iam.sales.zone.dto.CreateSalesZoneRequest
import com.media.bus.iam.sales.zone.dto.RenameSalesZoneRequest
import com.media.bus.iam.sales.zone.dto.SalesZone
import com.media.bus.iam.sales.zone.facade.AdminSalesZoneFacade
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.*
import java.time.LocalDate
import java.util.*

/** 판매 구역 관리 컨트롤러 */
@Tag(
    name = "어드민 판매 구역 관리",
    description = "파트너가 잡을 수 있는 정류장의 구역과 구역별 시도·시군구를 적용 기간으로 관리한다. ADMIN_MASTER/ADMIN_DEVELOPER + MANAGE.",
)
@RestController
@Authorize(types = [MemberType.ADMIN_MASTER, MemberType.ADMIN_DEVELOPER], permissions = [Permission.MANAGE])
@RequestMapping("/api/v1/admin/sales/zone")
class AdminSalesZoneController(
    private val adminSalesZoneFacade: AdminSalesZoneFacade,
) {

    /** 구역을 이름순으로 조회한다 */
    @Operation(summary = "판매 구역 목록", description = "date(yyyy-MM-dd)를 생략하면 오늘(한국 날짜). 지역은 date에 적용 중이거나 그 뒤에 시작하는 것만 나온다.")
    @GetMapping
    fun findZones(
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) date: LocalDate?,
    ): ApiResponse<List<SalesZone>> = ApiResponse.success(adminSalesZoneFacade.findZones(date))

    /** 구역을 만든다 */
    @Operation(summary = "판매 구역 만들기", description = "PARTNER면 agencyId가 필수이고, 다른 종류에는 agencyId를 넣을 수 없다(A0059). 이름이 겹치면 A0061.")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun create(
        @CurrentMember requester: MemberPrincipal,
        @RequestBody @Valid request: CreateSalesZoneRequest,
    ): ApiResponse<SalesZone> = ApiResponse.success(adminSalesZoneFacade.create(requester.id, request))

    /** 구역 이름을 바꾼다 */
    @Operation(summary = "판매 구역 이름 바꾸기", description = "없는 구역은 A0056, 이름이 겹치면 A0061.")
    @PutMapping("/{zoneId}")
    fun rename(
        @CurrentMember requester: MemberPrincipal,
        @PathVariable zoneId: UUID,
        @RequestBody @Valid request: RenameSalesZoneRequest,
    ): ApiResponse<SalesZone> = ApiResponse.success(adminSalesZoneFacade.rename(requester.id, zoneId, request.name))

    /** 구역에 지역을 넣는다 */
    @Operation(
        summary = "구역에 지역 넣기",
        description = "시도 2자리 또는 시군구 5자리 코드를 한 번에 1~50개 넣는다. 모두 넣거나 하나도 넣지 않는다. " +
            "같은 기간에 다른 구역(상위·하위 포함)이나 같은 요청 안에서 겹치면 A0058, 사용 중이 아닌 코드는 A0060.",
    )
    @PostMapping("/{zoneId}/districts")
    @ResponseStatus(HttpStatus.CREATED)
    fun addDistricts(
        @CurrentMember requester: MemberPrincipal,
        @PathVariable zoneId: UUID,
        @RequestBody @Valid request: AddSalesZoneDistrictsRequest,
    ): ApiResponse<SalesZone> = ApiResponse.success(adminSalesZoneFacade.addDistricts(requester.id, zoneId, request))

    /** 구역의 지역에 마지막 적용일을 정한다 */
    @Operation(
        summary = "구역에서 지역 빼기",
        description = "effectiveTo(yyyy-MM-dd)는 마지막 적용일이다. 시작일보다 앞이면 배정을 지운다. 그 구역에 없는 배정은 A0062, 늘려서 겹치면 A0058.",
    )
    @DeleteMapping("/{zoneId}/districts/{districtId}")
    fun endDistrict(
        @CurrentMember requester: MemberPrincipal,
        @PathVariable zoneId: UUID,
        @PathVariable districtId: UUID,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) effectiveTo: LocalDate,
    ): ApiResponse<SalesZone> = ApiResponse.success(adminSalesZoneFacade.endDistrict(requester.id, zoneId, districtId, effectiveTo))
}
