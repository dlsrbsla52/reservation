package com.media.bus.iam.admin.controller

import com.media.bus.common.web.response.ApiResponse
import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.contract.security.annotation.Authorize
import com.media.bus.contract.security.annotation.CurrentMember
import com.media.bus.iam.admin.dto.AppendGradeRowsRequest
import com.media.bus.iam.admin.dto.CreateGradeTableRequest
import com.media.bus.iam.admin.dto.ImportRouteFileStopsRequest
import com.media.bus.iam.admin.facade.AdminStopGradeFacade
import com.media.bus.iam.port.dto.stop.GradeActivateResponse
import com.media.bus.iam.port.dto.stop.GradeReport
import com.media.bus.iam.port.dto.stop.GradeTable
import com.media.bus.iam.port.dto.stop.GradeTableRowsResponse
import com.media.bus.iam.port.dto.stop.ManagedStop
import com.media.bus.iam.port.dto.stop.RouteFileImportResponse
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.*

/** 노선정류소 올리기, 등급표 올리기·확인·적용, 관리 대상 정류장 조회 컨트롤러 */
@Tag(
    name = "어드민 등급표와 관리 대상 정류장",
    description = "관리자 사이트 전용. ADMIN_MASTER/ADMIN_DEVELOPER + MANAGE 권한 필요. 파일은 브라우저에서 읽어 줄 단위로 올린다.",
)
@RestController
@Authorize(types = [MemberType.ADMIN_MASTER, MemberType.ADMIN_DEVELOPER], permissions = [Permission.MANAGE])
@RequestMapping("/api/v1/admin/stop")
class AdminStopGradeController(
    private val facade: AdminStopGradeFacade,
) {

    @Operation(
        summary = "노선정류소 올리기",
        description = "DB에 없는 정류장만 넣는다. 한 번에 1~1,000줄(S0026). 형식이 틀린 줄은 이유 코드와 함께 돌려주고 나머지는 넣는다.",
    )
    @PostMapping("/route-file/stops")
    fun importRouteFileStops(
        @CurrentMember principal: MemberPrincipal,
        @RequestBody @Valid request: ImportRouteFileStopsRequest,
    ): ApiResponse<RouteFileImportResponse> = ApiResponse.success(facade.importRouteFileStops(principal.id, request.rows))

    @Operation(summary = "등급표 목록", description = "만든 순서의 반대(최신순)로 준다.")
    @GetMapping("/grade-tables")
    fun getGradeTables(): ApiResponse<List<GradeTable>> = ApiResponse.success(facade.getGradeTables())

    @Operation(summary = "등급표 만들기", description = "줄이 없는 준비 중(DRAFT) 등급표를 만든다.")
    @PostMapping("/grade-tables")
    fun createGradeTable(
        @CurrentMember principal: MemberPrincipal,
        @RequestBody @Valid request: CreateGradeTableRequest,
    ): ApiResponse<GradeTable> = ApiResponse.success(facade.createGradeTable(principal.id, request))

    @Operation(
        summary = "등급표 줄 올리기",
        description = "준비 중(DRAFT)인 등급표에만 올릴 수 있다(S0024). 같은 줄 번호는 덮어쓴다. 한 번에 1~1,000줄(S0026).",
    )
    @PostMapping("/grade-tables/{id}/stops")
    fun appendGradeRows(
        @PathVariable id: UUID,
        @RequestBody @Valid request: AppendGradeRowsRequest,
    ): ApiResponse<GradeTableRowsResponse> = ApiResponse.success(facade.appendGradeRows(id, request.rows))

    @Operation(
        summary = "등급표 확인 보고서",
        description = "등급별 수, 적용을 막는 오류, DB에 없거나 코드가 다르거나 이름만 다른 정류장을 준다. 목록은 각각 200건까지이고 개수는 전체다.",
    )
    @GetMapping("/grade-tables/{id}/report")
    fun getGradeReport(@PathVariable id: UUID): ApiResponse<GradeReport> = ApiResponse.success(facade.getGradeReport(id))

    @Operation(
        summary = "등급표 적용",
        description = "준비 중(DRAFT)이거나 적용 중(CURRENT)인 등급표만 적용한다. 막는 오류가 있거나 지난 등급표면 409(S0025). " +
            "적용 중인 등급표를 다시 적용하면 그사이 DB에 생긴 정류장만 더 등록한다.",
    )
    @PostMapping("/grade-tables/{id}/activate")
    fun activateGradeTable(
        @CurrentMember principal: MemberPrincipal,
        @PathVariable id: UUID,
    ): ApiResponse<GradeActivateResponse> = ApiResponse.success(facade.activateGradeTable(principal.id, id))

    @Operation(summary = "등급표 삭제", description = "준비 중(DRAFT)인 등급표만 지울 수 있다(S0024).")
    @DeleteMapping("/grade-tables/{id}")
    fun deleteGradeTable(@CurrentMember principal: MemberPrincipal, @PathVariable id: UUID): ApiResponse<Unit?> {
        facade.deleteGradeTable(principal.id, id)

        return ApiResponse.successWithMessage("등급표가 삭제되었습니다.")
    }

    @Operation(
        summary = "관리 대상 정류장 목록",
        description = "keyword(이름·정류장 ID·정류장 번호 부분 일치)와 grade(SSA|SA|A|B)로 거른다. 등급이 없거나 지역이 비면 그 칸이 빠진다.",
    )
    @GetMapping("/managed")
    fun getManagedStops(
        @RequestParam(required = false) keyword: String?,
        @RequestParam(required = false) grade: String?,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "20") size: Int,
    ): ApiResponse<PageResult<ManagedStop>> = ApiResponse.success(facade.getManagedStops(keyword, grade, page, size))
}
