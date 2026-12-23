package com.media.bus.stop.controller

import com.media.bus.common.web.response.ApiResponse
import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.contract.entity.member.MemberCategory
import com.media.bus.contract.security.annotation.Authorize
import com.media.bus.stop.dto.request.StopSearchCriteria
import com.media.bus.stop.dto.response.BusStopResponse
import com.media.bus.stop.service.StopService
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.*

@Tag(name = "정류장 API", description = "버스 정류장의 정보 등과 관련된 API")
@RestController
@RequestMapping("/api/v1/stop")
class StopController(
    private val stopService: StopService,
) {

    @Operation(
        summary = "정류소 목록/조회",
        description = "식별자(pk/stopId/arsNo/stopName) 중 하나가 있으면 해당 기준으로 조회한다(우선순위 pk → stopId → arsNo → stopName). " +
            "stopId는 9자리 표준 정류소 ID(단건), arsNo는 5자리 정류장 번호(겹칠 수 있어 여러 건)다. " +
            "식별자가 없으면 전체 정류소를 페이지네이션으로 반환하며, " +
            "keyword(정류소명·표준 ID·정류장 번호 부분 일치)와 stopsType(정류소 유형)으로 필터링할 수 있고, " +
            "bookableOnly=true면 식별자 조회와 목록 모두 부킹할 수 있는 정류소(관리 중이고 적용 중인 등급표에 등급이 있는 곳)만 준다. " +
            "식별자로 찾은 정류소가 부킹할 수 없으면 빈 목록이다.",
    )
    @Authorize(categories = [MemberCategory.USER, MemberCategory.BUSINESS, MemberCategory.ADMIN])
    @GetMapping
    fun getBusStop(
        @RequestParam(required = false) pk: UUID?,
        @RequestParam(required = false) stopId: String?,
        @RequestParam(required = false) stopName: String?,
        @RequestParam(required = false) arsNo: String?,
        @RequestParam(required = false) keyword: String?,
        @RequestParam(required = false) stopsType: String?,
        @RequestParam(defaultValue = "false") bookableOnly: Boolean,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "20") size: Int,
    ): ApiResponse<PageResult<BusStopResponse>> {
        val hasCriteria = pk != null || stopId != null || stopName != null || arsNo != null

        return if (hasCriteria) {
            val list = stopService.getBusStop(
                StopSearchCriteria.of(
                    pk = pk?.let {
                        setOf(it)
                    },
                    stopId = stopId,
                    arsNo = arsNo,
                    stopName = stopName,
                ),
                bookableOnly,
            )
            ApiResponse.success(
                PageResult(items = list, totalCnt = list.size.toLong(), pageRows = size, pageNum = 0),
            )
        } else {
            ApiResponse.success(stopService.getBusStopPage(page, size, keyword, stopsType, bookableOnly))
        }
    }
}
