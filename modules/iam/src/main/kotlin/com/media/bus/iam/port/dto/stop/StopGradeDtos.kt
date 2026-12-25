package com.media.bus.iam.port.dto.stop

import com.fasterxml.jackson.annotation.JsonProperty
import java.math.BigDecimal
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

/** 노선정류소 파일의 한 줄 */
data class RouteFileStopRow(
    val stopId: String?,
    val arsNo: String?,
    val stopName: String?,
    @get:JsonProperty("xCrd")
    val xCrd: String?,
    @get:JsonProperty("yCrd")
    val yCrd: String?,
)

/** 넣지 않은 노선정류소 줄. reason은 이유 코드다 */
data class RouteFileRejectedRow(
    val stopId: String?,
    val reason: String,
)

/** 노선정류소 넣기 결과 */
data class RouteFileImportResponse(
    val insertedCount: Int,
    val existingCount: Int,
    val rejectedCount: Int,
    val rejected: List<RouteFileRejectedRow>,
)

/** 등급표 */
data class GradeTable(
    val id: UUID,
    val baseDate: LocalDate,
    val status: String,
    val declaredCount: Int,
    val rowCount: Int,
    val memo: String?,
    val createdAt: OffsetDateTime,
    val activatedAt: OffsetDateTime?,
)

/** 등급표의 한 줄 */
data class GradeTableRow(
    val lineNo: Int,
    val stopId: String?,
    val arsNo: String?,
    val stopName: String?,
    val grade: String?,
)

/** 등급표 줄 올리기 결과 */
data class GradeTableRowsResponse(
    val receivedCount: Int,
    val rowCount: Int,
)

/** 등급표 적용을 막는 오류 */
data class GradeBlockingError(
    val type: String,
    val lineNo: Int?,
    val stopId: String?,
    val arsNo: String?,
    val stopName: String?,
    val message: String,
)

/** 등급표의 줄과 DB 정류장의 차이 */
data class GradeStopIssue(
    val stopId: String,
    val arsNo: String,
    val stopName: String,
    val currentArsNo: String?,
    val currentStopName: String?,
)

/** 등급표 보고서. countsByGrade는 네 등급을 항상 담는다 */
data class GradeReport(
    val table: GradeTable,
    val countsByGrade: Map<String, Int>,
    val blockingErrorCount: Int,
    val blockingErrors: List<GradeBlockingError>,
    val missingCount: Int,
    val missingStops: List<GradeStopIssue>,
    val codeMismatchCount: Int,
    val codeMismatches: List<GradeStopIssue>,
    val nameDifferenceCount: Int,
    val nameDifferences: List<GradeStopIssue>,
    val canActivate: Boolean,
)

/** 등급표 적용 결과 */
data class GradeActivateResponse(
    val registeredCount: Int,
    val unregisteredCount: Int,
)

/** 관리 대상 정류장 */
data class ManagedStop(
    val stopId: UUID,
    val standardStopId: String,
    val arsNo: String?,
    val stopName: String,
    val grade: String?,
    val status: String,
    val regionName: String?,
)

/** 부킹할 수 있는 정류장 (`StopAdminPort` 응답) */
data class BookableStopInfo(
    val stopId: UUID,
    val standardStopId: String,
    val arsNo: String?,
    val stopName: String,
)

/** 관리 대상 정류장의 현재 등급과 부킹 가능 여부 (`BookingStopLookupPort` 응답) */
data class ManagedStopInfo(
    val grade: String?,
    val bookable: Boolean,
)

/** 현재 등급표에서 코드로 찾은 줄 (`StopGradeAdminPort` 응답). 아직 등록되지 않았으면 stopId가 비어 있다 */
data class GradeCandidateInfo(
    val standardStopId: String,
    val arsNo: String,
    val stopName: String,
    val stopId: UUID?,
)

/** 등급별 월 단가 (`StopGradeAdminPort` 응답). 등급과 상태는 이름 문자열이고 상태는 `SCHEDULED`·`CURRENT`·`SUPERSEDED`다 */
data class GradePrice(
    val id: UUID,
    val grade: String,
    val effectiveFrom: LocalDate,
    val monthlyPrice: BigDecimal,
    val state: String,
    val createdBy: UUID,
    val createdAt: OffsetDateTime,
)
