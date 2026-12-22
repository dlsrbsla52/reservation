package com.media.bus.iam.port

import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.iam.port.dto.stop.*
import java.math.BigDecimal
import java.time.LocalDate
import java.util.*

/** 등급표와 관리 대상 정류장 관리가 쓰는 stop 모듈 포트 */
interface StopGradeAdminPort {

    /** DB에 없는 정류장만 넣는다. 줄이 없거나 1,000줄을 넘으면 400(S0026). */
    fun importRouteFileStops(rows: List<RouteFileStopRow>, adminId: UUID): RouteFileImportResponse

    /** 등급표를 최신순으로 조회한다. */
    fun getGradeTables(): List<GradeTable>

    fun createGradeTable(
        baseDate: LocalDate,
        declaredCount: Int,
        memo: String?,
        adminId: UUID,
    ): GradeTable

    /** 등급표 줄을 저장한다. 없으면 404(S0023), DRAFT가 아니면 409(S0024). */
    fun appendGradeRows(tableId: UUID, rows: List<GradeTableRow>): GradeTableRowsResponse

    fun getGradeReport(tableId: UUID): GradeReport

    /** 등급표를 적용한다. 막는 오류가 있거나 RETIRED면 409(S0025). */
    fun activateGradeTable(tableId: UUID, adminId: UUID): GradeActivateResponse

    /** DRAFT 등급표를 지우고, 지운 등급표를 돌려준다. */
    fun deleteGradeTable(tableId: UUID): GradeTable

    /** 관리 대상 정류장을 조회한다. grade가 등급 이름이 아니면 400. */
    fun getManagedStops(
        keyword: String?,
        grade: String?,
        page: Int,
        size: Int,
    ): PageResult<ManagedStop>

    /** 현재 등급표에서 5자리 코드로 찾는다. 없는 코드는 맵에 없다. */
    fun findGradeCandidates(arsNos: Collection<String>): Map<String, List<GradeCandidateInfo>>

    /** 등급별 단가를 모두 오늘(한국 날짜) 기준 상태와 함께 조회한다. */
    fun getGradePrices(): List<GradePrice>

    /** 등급별 단가를 등록한다. 모르는 등급, 어제 이전 시작일, 0 이하나 원 단위가 아닌 금액은 400(00260), 같은 등급과 시작일이 있으면 409(S0028). */
    fun createGradePrice(
        grade: String,
        effectiveFrom: LocalDate,
        monthlyPrice: BigDecimal,
        adminId: UUID,
    ): GradePrice

    /** 시작일이 오늘 이후인 등급별 단가를 지우고 지운 값을 돌려준다. 없으면 404(S0030), 어제 이전에 시작했으면 409(S0029). */
    fun deleteGradePrice(id: UUID): GradePrice
}
