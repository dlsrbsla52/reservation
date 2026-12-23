package com.media.bus.stop.grade.dto

import com.media.bus.stop.grade.entity.enums.GradeErrorType
import com.media.bus.stop.grade.entity.enums.GradeTableStatus
import com.media.bus.stop.grade.entity.enums.SalesGrade
import jakarta.validation.constraints.Positive
import jakarta.validation.constraints.Size
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

/** 등급표 만들기 입력. 서비스 진입점이 InputValidator로 검사한다 */
data class GradeTableCreateInput(
    @field:Positive
    val declaredCount: Int,
    @field:Size(max = 200)
    val memo: String?,
)

/** 등급표의 한 줄. 줄 번호 말고는 파일 값 그대로라 비어 있을 수 있다 */
data class GradeTableRow(
    val lineNo: Int,
    val stopId: String?,
    val arsNo: String?,
    val stopName: String?,
    val grade: String?,
)

/** 등급표 */
data class GradeTableView(
    val id: UUID,
    val baseDate: LocalDate,
    val status: GradeTableStatus,
    val declaredCount: Int,
    val rowCount: Int,
    val memo: String?,
    val createdAt: OffsetDateTime,
    val activatedAt: OffsetDateTime?,
)

/** 줄 올리기 결과. rowCount는 지금까지 저장된 줄 수다 */
data class GradeAppendResult(
    val receivedCount: Int,
    val rowCount: Int,
)

/** 적용을 막는 오류 하나. 표 전체의 오류면 줄 값이 비어 있다 */
data class GradeBlockingError(
    val type: GradeErrorType,
    val lineNo: Int?,
    val stopId: String?,
    val arsNo: String?,
    val stopName: String?,
    val message: String,
)

/** 등급표의 줄과 DB 정류장의 차이. DB에 없으면 current 값이 비어 있다 */
data class GradeStopIssue(
    val stopId: String,
    val arsNo: String,
    val stopName: String,
    val currentArsNo: String?,
    val currentStopName: String?,
)

/** 등급표 보고서. 목록은 200건까지, 개수는 전체다 */
data class GradeReport(
    val table: GradeTableView,
    val countsByGrade: Map<SalesGrade, Int>,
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

/** 등급표 적용 결과. registeredCount는 이번에 새로 등록하거나 다시 켠 정류장 수다 */
data class GradeActivateResult(
    val registeredCount: Int,
    val unregisteredCount: Int,
)
