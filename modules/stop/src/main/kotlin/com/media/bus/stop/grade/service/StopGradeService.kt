package com.media.bus.stop.grade.service

import com.media.bus.stop.grade.dto.GradeActivateResult
import com.media.bus.stop.grade.dto.GradeAppendResult
import com.media.bus.stop.grade.dto.GradeReport
import com.media.bus.stop.grade.dto.GradeTableRow
import com.media.bus.stop.grade.dto.GradeTableView
import com.media.bus.stop.grade.repository.GradeTableRepository
import com.media.bus.stop.grade.repository.ManagedStopRepository
import com.media.bus.stop.repository.StopRepository
import java.time.LocalDate
import java.util.*

/** 등급표를 올리고 적용하는 서비스 */
class StopGradeService(
    private val gradeTableRepository: GradeTableRepository,
    private val managedStopRepository: ManagedStopRepository,
    private val stopRepository: StopRepository,
) {

    /** 준비 중(DRAFT)인 등급표를 만든다 */
    fun create(
        baseDate: LocalDate,
        declaredCount: Int,
        memo: String?,
        adminId: UUID,
    ): GradeTableView = TODO()

    /** 줄을 저장한다. 같은 줄 번호는 덮어쓴다 */
    fun appendRows(tableId: UUID, rows: List<GradeTableRow>): GradeAppendResult = TODO()

    fun report(tableId: UUID): GradeReport = TODO()

    /** 등급표를 적용하고 정류장을 관리 대상으로 등록한다. 적용 중이면 빠진 정류장만 더 등록한다 */
    fun activate(tableId: UUID, adminId: UUID): GradeActivateResult = TODO()

    /** 준비 중인 등급표를 지우고, 지운 등급표를 돌려준다 */
    fun delete(tableId: UUID): GradeTableView = TODO()

    /** 등급표를 최신순으로 돌려준다 */
    fun findAll(): List<GradeTableView> = TODO()
}
