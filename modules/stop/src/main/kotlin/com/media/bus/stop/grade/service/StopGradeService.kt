package com.media.bus.stop.grade.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.validation.InputValidator
import com.media.bus.stop.grade.dto.GradeActivateResult
import com.media.bus.stop.grade.dto.GradeAppendResult
import com.media.bus.stop.grade.dto.GradeBlockingError
import com.media.bus.stop.grade.dto.GradeReport
import com.media.bus.stop.grade.dto.GradeStopIssue
import com.media.bus.stop.grade.dto.GradeTableCreateInput
import com.media.bus.stop.grade.dto.GradeTableRow
import com.media.bus.stop.grade.dto.GradeTableView
import com.media.bus.stop.grade.entity.enums.GradeErrorType
import com.media.bus.stop.grade.entity.enums.GradeTableStatus
import com.media.bus.stop.grade.entity.enums.ManagedStopStatus
import com.media.bus.stop.grade.entity.enums.SalesGrade
import com.media.bus.stop.grade.repository.GradeLine
import com.media.bus.stop.grade.repository.GradeTableRepository
import com.media.bus.stop.grade.repository.ManagedStopRepository
import com.media.bus.stop.repository.StopKey
import com.media.bus.stop.repository.StopRepository
import com.media.bus.stop.result.StopResult
import com.media.bus.stop.support.StopIdentity
import com.media.bus.stop.support.StopName
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.sql.SQLException
import java.time.LocalDate
import java.util.*

/** 등급표를 올리고 적용하는 서비스 */
@Service
class StopGradeService(
    private val gradeTableRepository: GradeTableRepository,
    private val managedStopRepository: ManagedStopRepository,
    private val stopRepository: StopRepository,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** 준비 중(DRAFT)인 등급표를 만든다. 줄 수가 1보다 작거나 메모가 200자를 넘으면 00260이다 */
    @Transactional
    fun create(
        baseDate: LocalDate,
        declaredCount: Int,
        memo: String?,
        adminId: UUID,
    ): GradeTableView {
        InputValidator.validate(GradeTableCreateInput(declaredCount, memo))
        val created = gradeTableRepository.create(baseDate, declaredCount, memo, adminId)
        log.info("[StopGradeService] 등급표 생성: tableId={}, declaredCount={}", created.id, declaredCount)

        return created
    }

    /** 줄을 저장한다. 같은 줄 번호는 덮어쓴다 */
    @Transactional
    fun appendRows(tableId: UUID, rows: List<GradeTableRow>): GradeAppendResult {
        val table = findLocked(tableId)
        if (table.status != GradeTableStatus.DRAFT) throw BusinessException(StopResult.GRADE_TABLE_NOT_DRAFT)
        if (rows.isEmpty() || rows.size > MAX_APPEND_ROWS) throw BusinessException(StopResult.INVALID_IMPORT_ROW_COUNT)

        val lines = rows.associateBy { it.lineNo }.values.map(::toLine)
        gradeTableRepository.replaceLines(tableId, lines)

        return GradeAppendResult(receivedCount = rows.size, rowCount = gradeTableRepository.countLines(tableId))
    }

    @Transactional(readOnly = true)
    fun report(tableId: UUID): GradeReport {
        val table = gradeTableRepository.findView(tableId) ?: throw BusinessException(StopResult.GRADE_TABLE_NOT_FOUND)
        val lines = gradeTableRepository.findLines(tableId)
        val errors = blockingErrors(table, lines)
        val issues = stopIssues(lines)
        val countsByGrade = SalesGrade.entries.associateWith { grade -> lines.count { it.grade == grade.name } }

        return GradeReport(
            table = table,
            countsByGrade = countsByGrade,
            blockingErrorCount = errors.size,
            blockingErrors = errors.take(REPORT_LIMIT),
            missingCount = issues.missing.size,
            missingStops = issues.missing.take(REPORT_LIMIT),
            codeMismatchCount = issues.codeMismatches.size,
            codeMismatches = issues.codeMismatches.take(REPORT_LIMIT),
            nameDifferenceCount = issues.nameDifferences.size,
            nameDifferences = issues.nameDifferences.take(REPORT_LIMIT),
            canActivate = errors.isEmpty() && table.status != GradeTableStatus.RETIRED,
        )
    }

    /** 등급표를 적용하고 정류장을 관리 대상으로 등록한다. 적용 중이면 빠진 정류장만 더 등록한다 */
    @Transactional
    fun activate(tableId: UUID, adminId: UUID): GradeActivateResult {
        val table = findLocked(tableId)
        val lines = gradeTableRepository.findLines(tableId)

        if (table.status == GradeTableStatus.RETIRED || blockingErrors(table, lines).isNotEmpty()) {
            throw BusinessException(StopResult.GRADE_TABLE_NOT_ACTIVATABLE)
        }

        try {
            if (table.status == GradeTableStatus.DRAFT) switchCurrent(tableId, adminId)
        } catch (e: ExposedSQLException) {
            if (!isUniqueViolation(e)) throw e
            throw BusinessException(StopResult.GRADE_TABLE_NOT_ACTIVATABLE)
        }

        val result = register(tableId, lines, adminId)
        log.info(
            "[StopGradeService] 등급표 적용: tableId={}, registered={}, unregistered={}",
            tableId,
            result.registeredCount,
            result.unregisteredCount,
        )

        return result
    }

    /** 준비 중인 등급표를 지우고, 지운 등급표를 돌려준다 */
    @Transactional
    fun delete(tableId: UUID): GradeTableView {
        val table = findLocked(tableId)
        if (table.status != GradeTableStatus.DRAFT) throw BusinessException(StopResult.GRADE_TABLE_NOT_DRAFT)

        gradeTableRepository.delete(tableId)
        log.info("[StopGradeService] 등급표 삭제: tableId={}, rowCount={}", tableId, table.rowCount)

        return table
    }

    /** 등급표를 최신순으로 돌려준다 */
    @Transactional(readOnly = true)
    fun findAll(): List<GradeTableView> = gradeTableRepository.findAllViews()

    private fun findLocked(tableId: UUID): GradeTableView =
        gradeTableRepository.findView(tableId, lock = true) ?: throw BusinessException(StopResult.GRADE_TABLE_NOT_FOUND)

    /** 잠그는 동안 다른 적용이 적용 중인 등급표를 바꿨으면 S0025로 거절한다 */
    private fun switchCurrent(tableId: UUID, adminId: UUID) {
        val locked = gradeTableRepository.lockCurrent()
        if (locked != gradeTableRepository.findCurrentId()) throw BusinessException(StopResult.GRADE_TABLE_NOT_ACTIVATABLE)

        gradeTableRepository.retireCurrent()
        gradeTableRepository.markCurrent(tableId, adminId)
    }

    /** 등급표의 정류장 가운데 ID와 코드가 모두 맞는 것을 관리 대상으로 등록하고 줄과 잇는다 */
    private fun register(
        tableId: UUID,
        lines: List<GradeLine>,
        adminId: UUID,
    ): GradeActivateResult {
        val stops = stopRepository.findKeysByStopIds(lines.mapNotNull { it.standardStopId })
        val matched = lines.mapNotNull { line -> stops[line.standardStopId]?.takeIf { it.arsNo == line.arsNo }?.let { line to it } }
        val matchedPks = matched.map { it.second.id }

        val before = managedStopRepository.findByStopPks(matchedPks)
        managedStopRepository.insertAll(matchedPks.filter { it !in before }, adminId)
        val reactivated = before.values.filter { it.status == ManagedStopStatus.INACTIVE }.map { it.id }
        managedStopRepository.reactivate(reactivated)

        val managedByPk = managedStopRepository.findByStopPks(matchedPks)
        gradeTableRepository.linkManagedStops(
            tableId,
            matched.associate { (line, stop) -> line.lineNo to managedByPk.getValue(stop.id).id },
        )

        return GradeActivateResult(
            registeredCount = matchedPks.count { it !in before } + reactivated.size,
            unregisteredCount = lines.size - matched.size,
        )
    }

    private fun blockingErrors(table: GradeTableView, lines: List<GradeLine>): List<GradeBlockingError> {
        val errors = mutableListOf<GradeBlockingError>()

        if (lines.size != table.declaredCount) {
            errors += GradeBlockingError(
                type = GradeErrorType.ROW_COUNT_MISMATCH,
                lineNo = null,
                stopId = null,
                arsNo = null,
                stopName = null,
                message = GradeErrorType.ROW_COUNT_MISMATCH.displayName,
            )
        }

        val duplicated = lines.mapNotNull { it.standardStopId?.takeIf(StopIdentity::isStandardStopId) }
            .groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        lines.forEach { line ->
            if (!isValidStopId(line.standardStopId)) errors += error(GradeErrorType.INVALID_STOP_ID, line)
            if (line.arsNo == null || !StopIdentity.isArsNo(line.arsNo)) errors += error(GradeErrorType.INVALID_ARS_NO, line)
            if (SalesGrade.fromName(line.grade.orEmpty()) == null) errors += error(GradeErrorType.UNKNOWN_GRADE, line)
            if (line.standardStopId in duplicated) errors += error(GradeErrorType.DUPLICATED_STOP_ID, line)
        }

        return errors
    }

    private fun error(type: GradeErrorType, line: GradeLine) = GradeBlockingError(
        type = type,
        lineNo = line.lineNo,
        stopId = line.standardStopId,
        arsNo = line.arsNo,
        stopName = line.stopName,
        message = type.displayName,
    )

    /** ID와 코드 형식이 맞는 줄을 DB 정류장과 견줘 없는 것, 코드가 다른 것, 이름만 다른 것으로 나눈다 */
    private fun stopIssues(lines: List<GradeLine>): StopIssues {
        val checkable = lines.filter { isValidStopId(it.standardStopId) && it.arsNo != null && StopIdentity.isArsNo(it.arsNo) }
        val stops = stopRepository.findKeysByStopIds(checkable.mapNotNull { it.standardStopId })
        val missing = mutableListOf<GradeStopIssue>()
        val codeMismatches = mutableListOf<GradeStopIssue>()
        val nameDifferences = mutableListOf<GradeStopIssue>()
        checkable.forEach { line ->
            val stop = stops[line.standardStopId]
            val issue = issue(line, stop)

            when {
                stop == null -> missing += issue
                stop.arsNo != line.arsNo -> codeMismatches += issue
                StopName.normalize(stop.stopName) != StopName.normalize(line.stopName.orEmpty()) -> nameDifferences += issue
            }
        }

        return StopIssues(missing, codeMismatches, nameDifferences)
    }

    private fun issue(line: GradeLine, stop: StopKey?) = GradeStopIssue(
        stopId = line.standardStopId.orEmpty(),
        arsNo = line.arsNo.orEmpty(),
        stopName = line.stopName.orEmpty(),
        currentArsNo = stop?.arsNo,
        currentStopName = stop?.stopName,
    )

    private fun isValidStopId(value: String?): Boolean = value != null && StopIdentity.isStandardStopId(value)

    private fun isUniqueViolation(error: ExposedSQLException): Boolean =
        generateSequence<Throwable>(error) { it.cause }.filterIsInstance<SQLException>().any { it.sqlState == UNIQUE_VIOLATION }

    /** 저장 칸보다 긴 값은 잘라 받는다. 잘린 값은 어차피 형식 오류로 보고된다 */
    private fun toLine(row: GradeTableRow) = GradeLine(
        lineNo = row.lineNo,
        standardStopId = row.stopId?.trim()?.take(MAX_ID_LENGTH),
        arsNo = row.arsNo?.trim()?.let { StopIdentity.normalizeGradeArsNo(it) ?: it }?.take(MAX_ID_LENGTH),
        stopName = row.stopName?.let(StopName::normalize)?.take(MAX_NAME_LENGTH),
        grade = row.grade?.trim()?.take(MAX_GRADE_LENGTH),
    )

    private class StopIssues(
        val missing: List<GradeStopIssue>,
        val codeMismatches: List<GradeStopIssue>,
        val nameDifferences: List<GradeStopIssue>,
    )

    private companion object {

        const val MAX_APPEND_ROWS = 1_000
        const val REPORT_LIMIT = 200
        const val MAX_ID_LENGTH = 50
        const val MAX_NAME_LENGTH = 100
        const val MAX_GRADE_LENGTH = 20
        const val UNIQUE_VIOLATION = "23505"
    }
}
