package com.media.bus.stop.grade.support

import com.media.bus.stop.grade.dto.GradeBlockingError
import com.media.bus.stop.grade.dto.GradeStopIssue
import com.media.bus.stop.grade.entity.enums.GradeErrorType
import com.media.bus.stop.grade.entity.enums.SalesGrade
import com.media.bus.stop.grade.repository.GradeLine
import com.media.bus.stop.repository.StopKey
import com.media.bus.stop.support.StopIdentity
import com.media.bus.stop.support.StopName

/** 등급표 줄의 형식 검사와 정류장과의 차이 분류. DB를 읽지 않고 받은 값으로만 판정한다 */
object GradeTableCheck {

    /** 적용을 막는 오류를 표 전체, 줄 순서로 돌려준다 */
    fun blockingErrors(declaredCount: Int, lines: List<GradeLine>): List<GradeBlockingError> {
        val errors = mutableListOf<GradeBlockingError>()
        if (lines.size != declaredCount) errors += blockingError(GradeErrorType.ROW_COUNT_MISMATCH, null)

        val duplicated = lines.mapNotNull { it.standardStopId?.takeIf(StopIdentity::isStandardStopId) }
            .groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        lines.forEach { line ->
            if (!hasValidStopId(line)) errors += blockingError(GradeErrorType.INVALID_STOP_ID, line)
            if (!hasValidArsNo(line)) errors += blockingError(GradeErrorType.INVALID_ARS_NO, line)
            if (SalesGrade.fromName(line.grade.orEmpty()) == null) errors += blockingError(GradeErrorType.UNKNOWN_GRADE, line)
            if (line.standardStopId in duplicated) errors += blockingError(GradeErrorType.DUPLICATED_STOP_ID, line)
        }

        return errors
    }

    /** ID와 코드 형식이 맞아 정류장과 견줄 수 있는 줄 */
    fun comparableLines(lines: List<GradeLine>): List<GradeLine> = lines.filter { hasValidStopId(it) && hasValidArsNo(it) }

    /** 견줄 수 있는 줄을 정류장 ID별 정류장과 견줘 없는 것, 코드가 다른 것, 이름만 다른 것으로 나눈다 */
    fun compare(comparableLines: List<GradeLine>, stops: Map<String, StopKey>): GradeStopIssues {
        val missing = mutableListOf<GradeStopIssue>()
        val codeMismatches = mutableListOf<GradeStopIssue>()
        val nameDifferences = mutableListOf<GradeStopIssue>()
        comparableLines.forEach { line ->
            val stop = stops[line.standardStopId]
            val issue = issue(line, stop)

            when {
                stop == null -> missing += issue
                !isSameStop(line, stop) -> codeMismatches += issue
                StopName.normalize(stop.stopName) != StopName.normalize(line.stopName.orEmpty()) -> nameDifferences += issue
            }
        }

        return GradeStopIssues(missing, codeMismatches, nameDifferences)
    }

    /** 정류장 ID와 코드가 모두 맞아야 같은 정류장이다 */
    fun isSameStop(line: GradeLine, stop: StopKey): Boolean = stop.stopId == line.standardStopId && stop.arsNo == line.arsNo

    private fun hasValidStopId(line: GradeLine): Boolean = line.standardStopId?.let(StopIdentity::isStandardStopId) ?: false

    private fun hasValidArsNo(line: GradeLine): Boolean = line.arsNo?.let(StopIdentity::isArsNo) ?: false

    private fun blockingError(type: GradeErrorType, line: GradeLine?) = GradeBlockingError(
        type = type,
        lineNo = line?.lineNo,
        stopId = line?.standardStopId,
        arsNo = line?.arsNo,
        stopName = line?.stopName,
        message = type.displayName,
    )

    private fun issue(line: GradeLine, stop: StopKey?) = GradeStopIssue(
        stopId = line.standardStopId.orEmpty(),
        arsNo = line.arsNo.orEmpty(),
        stopName = line.stopName.orEmpty(),
        currentArsNo = stop?.arsNo,
        currentStopName = stop?.stopName,
    )
}

/** 등급표와 정류장의 차이를 종류별로 나눈 것 */
data class GradeStopIssues(
    val missing: List<GradeStopIssue>,
    val codeMismatches: List<GradeStopIssue>,
    val nameDifferences: List<GradeStopIssue>,
)
