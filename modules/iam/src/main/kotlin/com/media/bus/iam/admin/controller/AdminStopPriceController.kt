package com.media.bus.iam.admin.controller

import com.media.bus.common.web.response.ApiResponse
import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.contract.entity.member.MemberCategory
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.contract.security.annotation.Authorize
import com.media.bus.contract.security.annotation.CurrentMember
import com.media.bus.iam.admin.dto.*
import com.media.bus.iam.admin.facade.AdminStopPriceFacade
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.web.bind.annotation.*
import java.util.*

/** 어드민 사이트 전용 정류소 조회·단가 관리 컨트롤러 */
@Tag(
    name = "어드민 정류소 관리",
    description = "관리자 사이트 전용. 기본 ADMIN_MASTER/ADMIN_DEVELOPER + MANAGE, 단건 등록은 ADMIN + WRITE 권한 필요.",
)
@RestController
@Authorize(types = [MemberType.ADMIN_MASTER, MemberType.ADMIN_DEVELOPER], permissions = [Permission.MANAGE])
@RequestMapping("/api/v1/admin/stop")
class AdminStopPriceController(
    private val adminStopPriceFacade: AdminStopPriceFacade,
) {

    /** 정류소를 조회한다. */
    @Operation(
        summary = "정류소 조회",
        description = "식별자(pk/stopId/arsNo/stopName) 중 하나가 있으면 해당 기준으로 조회한다(우선순위 pk → stopId → arsNo → stopName). " +
            "stopId는 9자리 표준 정류소 ID(단건), arsNo는 5자리 정류장 번호(겹칠 수 있어 여러 건)다. " +
            "식별자가 없으면 전체 정류소를 페이지네이션으로 반환하며, " +
            "keyword(정류소명·표준 ID·정류장 번호 부분 일치)와 stopsType(정류소 유형)으로 필터링할 수 있다.",
    )
    @GetMapping
    fun getStop(
        @RequestParam(required = false) pk: UUID?,
        @RequestParam(required = false) stopId: String?,
        @RequestParam(required = false) stopName: String?,
        @RequestParam(required = false) arsNo: String?,
        @RequestParam(required = false) keyword: String?,
        @RequestParam(required = false) stopsType: String?,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "20") size: Int,
    ): ApiResponse<PageResult<StopResponse>> {
        val hasCriteria = pk != null || stopId != null || arsNo != null || stopName != null
        return if (hasCriteria) {
            val list = adminStopPriceFacade.getStop(pk = pk, stopId = stopId, arsNo = arsNo, stopName = stopName).map(StopResponse::of)
            ApiResponse.success(PageResult(items = list, totalCnt = list.size.toLong(), pageRows = size, pageNum = 0))
        } else {
            val result = adminStopPriceFacade.getStopPage(page, size, keyword, stopsType)
            ApiResponse.success(
                PageResult(
                    items = result.items.map(StopResponse::of),
                    totalCnt = result.totalCnt,
                    pageRows = result.pageRows,
                    pageNum = result.pageNum,
                ),
            )
        }
    }

    /** 정류소 단가를 조회한다. 등록된 단가가 없으면 data가 null인 성공 응답을 반환한다. */
    @Operation(summary = "정류소 단가 조회", description = "특정 정류소의 현재 단가를 조회합니다.")
    @GetMapping("/{stopId}/price")
    fun getStopPrice(@PathVariable stopId: UUID): ApiResponse<StopPriceResponse?> =
        ApiResponse.success(adminStopPriceFacade.getStopPrice(stopId)?.let(StopPriceResponse::of))

    /** 정류소 단가를 신규 등록한다. 이미 등록된 정류소는 stop 모듈에서 409 CONFLICT를 반환한다. */
    @Operation(summary = "정류소 단가 등록", description = "정류소에 단가를 신규 등록합니다.")
    @PostMapping("/price")
    fun createStopPrice(
        @CurrentMember requester: MemberPrincipal,
        @RequestBody @Valid request: CreateStopPriceRequest,
    ): ApiResponse<StopPriceResponse> =
        ApiResponse.success(
            StopPriceResponse.of(
                adminStopPriceFacade.createStopPrice(request.stopId, request.unitPrice, requester.id),
            ),
        )

    /** 정류소 단가를 수정한다. */
    @Operation(summary = "정류소 단가 수정", description = "정류소의 단가를 수정합니다.")
    @PutMapping("/{stopId}/price")
    fun updateStopPrice(
        @CurrentMember requester: MemberPrincipal,
        @PathVariable stopId: UUID,
        @RequestBody @Valid request: UpdateStopPriceRequest,
    ): ApiResponse<StopPriceResponse> =
        ApiResponse.success(
            StopPriceResponse.of(
                adminStopPriceFacade.updateStopPrice(stopId, request.unitPrice, requester.id),
            ),
        )

    /** 정류소 단가를 삭제한다. */
    @Operation(summary = "정류소 단가 삭제", description = "정류소의 단가를 삭제합니다.")
    @DeleteMapping("/{stopId}/price")
    fun deleteStopPrice(
        @CurrentMember requester: MemberPrincipal,
        @PathVariable stopId: UUID,
    ): ApiResponse<Unit?> {
        adminStopPriceFacade.deleteStopPrice(stopId, requester.id)
        return ApiResponse.successWithMessage("정류소 단가가 삭제되었습니다.")
    }

    /** 지도 영역(bbox) 내 정류소 마커를 조회한다. */
    @Operation(summary = "지도 영역 내 정류소 조회", description = "남서/북동 좌표로 영역 내 정류소 마커를 조회한다.")
    @GetMapping("/map/bounds")
    fun getStopsInBounds(
        @RequestParam swLat: String,
        @RequestParam swLng: String,
        @RequestParam neLat: String,
        @RequestParam neLng: String,
        @RequestParam(required = false) limit: Int?,
        @RequestParam(required = false) stopsType: String?,
    ): ApiResponse<StopBoundsResponse> =
        ApiResponse.success(
            StopBoundsResponse.of(adminStopPriceFacade.getStopsInBounds(swLat, swLng, neLat, neLng, limit, stopsType)),
        )

    /** 정류소를 단건 수기 등록한다. 등록자는 인증된 관리자 id로 기록된다. */
    @Operation(
        summary = "정류소 단건 등록",
        description = "정류소를 수기로 단건 등록합니다. stopId는 9자리 표준 정류소 ID(아니면 400 S0018), " +
            "arsNo는 5자리 정류장 번호이며 생략하거나 빈 문자열로 보낼 수 있다(형식이 다르면 400 S0019). 같은 stopId가 있으면 409 S0009.",
    )
    @Authorize(categories = [MemberCategory.ADMIN], permissions = [Permission.WRITE])
    @PostMapping("/simple")
    fun createSimpleStop(
        @CurrentMember requester: MemberPrincipal,
        @RequestBody @Valid request: CreateSimpleStopRequest,
    ): ApiResponse<Unit?> {
        adminStopPriceFacade.createSimpleStop(request.toPortRequest(), requester.id)
        return ApiResponse.success()
    }

    /** 서울 공공 API 전체 정류소를 일괄 등록·갱신한다. 장시간 걸릴 수 있다. */
    @Operation(
        summary = "정류소 일괄 등록",
        description = "공공 API 전체 정류소를 가져와 저장·갱신합니다. 표준 정류소 ID(9자리)·좌표 형식이 맞지 않는 행은 건너뛰고 failedCount로 셉니다. " +
            "모든 행이 거부되면 아무것도 저장하지 않고 500으로 끝납니다.",
    )
    @PostMapping("/register/bulk")
    fun registerBulk(): ApiResponse<StopBulkRegisterResponse> =
        ApiResponse.success(StopBulkRegisterResponse.of(adminStopPriceFacade.registerBulk()))
}
