package com.media.bus.stop.grade.repository

import com.media.bus.common.entity.common.UuidV7
import com.media.bus.common.time.SEOUL_ZONE
import com.media.bus.stop.grade.dto.GradeTableView
import com.media.bus.stop.grade.entity.GradeTableTable
import com.media.bus.stop.grade.entity.StopGradeTable
import com.media.bus.stop.grade.entity.enums.GradeTableStatus
import com.media.bus.stop.repository.LOOKUP_CHUNK
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.count
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.statements.BatchUpdateStatement
import org.jetbrains.exposed.v1.jdbc.batchInsert
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.statements.toExecutable
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.jdbc.update
import org.springframework.stereotype.Repository
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

/** 등급표와 등급표 줄 저장소 */
@Repository
class GradeTableRepository {

    /** 준비 중(DRAFT)인 등급표를 만든다 */
    fun create(
        baseDate: LocalDate,
        declaredCount: Int,
        memo: String?,
        adminId: UUID,
    ): GradeTableView {
        val now = OffsetDateTime.now(SEOUL_ZONE)
        val id = UuidV7.generate()
        GradeTableTable.insert {
            it[GradeTableTable.id] = id
            it[GradeTableTable.baseDate] = baseDate
            it[status] = GradeTableStatus.DRAFT
            it[GradeTableTable.declaredCount] = declaredCount
            it[GradeTableTable.memo] = memo
            it[createdBy] = adminId
            it[createdAt] = now
            it[updatedAt] = now
        }

        return GradeTableView(id, baseDate, GradeTableStatus.DRAFT, declaredCount, 0, memo, now, null)
    }

    /** 등급표 행을 잠그고 상태만 읽는다. 없으면 null이다 */
    fun lockStatus(id: UUID): GradeTableStatus? =
        GradeTableTable.select(GradeTableTable.status)
            .where { GradeTableTable.id eq id }
            .forUpdate()
            .map { it[GradeTableTable.status] }
            .firstOrNull()

    /** 등급표를 찾는다. lock이면 행을 잠가 적용·삭제·줄 올리기가 겹치지 않게 한다 */
    fun findView(id: UUID, lock: Boolean = false): GradeTableView? {
        val query = GradeTableTable.selectAll().where { GradeTableTable.id eq id }
        val row = (if (lock) query.forUpdate() else query).firstOrNull() ?: return null

        return toView(row, countLines(id))
    }

    /** 등급표를 최신순으로 돌려준다 */
    fun findAllViews(): List<GradeTableView> {
        val counts = StopGradeTable.select(StopGradeTable.gradeTableId, StopGradeTable.id.count())
            .groupBy(StopGradeTable.gradeTableId)
            .associate { it[StopGradeTable.gradeTableId] to it[StopGradeTable.id.count()].toInt() }

        return GradeTableTable.selectAll()
            .orderBy(GradeTableTable.createdAt to SortOrder.DESC)
            .map { toView(it, counts[it[GradeTableTable.id].value] ?: 0) }
    }

    /** 적용 중인 등급표의 ID */
    fun findCurrentId(): UUID? =
        GradeTableTable.select(GradeTableTable.id)
            .where { GradeTableTable.status eq GradeTableStatus.CURRENT }
            .firstOrNull()?.get(GradeTableTable.id)?.value

    /** 적용 중인 등급표 행을 잠그고 그 ID를 돌려준다. 다른 적용이 그 행을 바꾸고 끝났으면 잠근 행이 없어 null이다 */
    fun lockCurrent(): UUID? =
        GradeTableTable.select(GradeTableTable.id)
            .where { GradeTableTable.status eq GradeTableStatus.CURRENT }
            .forUpdate()
            .map { it[GradeTableTable.id].value }
            .firstOrNull()

    fun retireCurrent() {
        GradeTableTable.update({ GradeTableTable.status eq GradeTableStatus.CURRENT }) {
            it[status] = GradeTableStatus.RETIRED
            it[updatedAt] = OffsetDateTime.now(SEOUL_ZONE)
        }
    }

    fun markCurrent(id: UUID, adminId: UUID) {
        val now = OffsetDateTime.now(SEOUL_ZONE)
        GradeTableTable.update({ GradeTableTable.id eq id }) {
            it[status] = GradeTableStatus.CURRENT
            it[activatedBy] = adminId
            it[activatedAt] = now
            it[updatedAt] = now
        }
    }

    /** 등급표와 그 줄을 지운다 */
    fun delete(id: UUID) {
        StopGradeTable.deleteWhere { gradeTableId eq id }
        GradeTableTable.deleteWhere { GradeTableTable.id eq id }
    }

    fun countLines(tableId: UUID): Int =
        StopGradeTable.selectAll().where { StopGradeTable.gradeTableId eq tableId }.count().toInt()

    /** 등급표의 줄을 줄 번호순으로 돌려준다 */
    fun findLines(tableId: UUID): List<GradeLine> =
        StopGradeTable.selectAll()
            .where { StopGradeTable.gradeTableId eq tableId }
            .orderBy(StopGradeTable.lineNo to SortOrder.ASC)
            .map {
                GradeLine(
                    lineNo = it[StopGradeTable.lineNo],
                    standardStopId = it[StopGradeTable.standardStopId],
                    arsNo = it[StopGradeTable.arsNo],
                    stopName = it[StopGradeTable.stopName],
                    grade = it[StopGradeTable.grade],
                )
            }

    /** 줄을 저장한다. 같은 줄 번호가 있으면 지우고 다시 넣는다. 부르는 쪽이 줄 번호를 겹치지 않게 넘긴다 */
    fun replaceLines(tableId: UUID, lines: List<GradeLine>) {
        StopGradeTable.deleteWhere { (gradeTableId eq tableId) and (lineNo inList lines.map { it.lineNo }) }
        StopGradeTable.batchInsert(lines, shouldReturnGeneratedValues = false) { line ->
            this[StopGradeTable.gradeTableId] = tableId
            this[StopGradeTable.lineNo] = line.lineNo
            this[StopGradeTable.standardStopId] = line.standardStopId
            this[StopGradeTable.arsNo] = line.arsNo
            this[StopGradeTable.stopName] = line.stopName
            this[StopGradeTable.grade] = line.grade
        }
    }

    /** 적용할 때 줄과 관리 대상 정류장을 잇는다. 이전에 이은 것은 먼저 모두 지운다 */
    fun linkManagedStops(tableId: UUID, managedStopIdByLineNo: Map<Int, UUID>) {
        StopGradeTable.update({ StopGradeTable.gradeTableId eq tableId }) { it[managedStopId] = null }
        if (managedStopIdByLineNo.isEmpty()) return

        val managedStopIdByLineId = StopGradeTable.select(StopGradeTable.id, StopGradeTable.lineNo)
            .where { StopGradeTable.gradeTableId eq tableId }
            .mapNotNull { row -> managedStopIdByLineNo[row[StopGradeTable.lineNo]]?.let { row[StopGradeTable.id] to it } }
        if (managedStopIdByLineId.isEmpty()) return

        val statement = BatchUpdateStatement(StopGradeTable)
        managedStopIdByLineId.forEach { (lineId, managedId) ->
            statement.addBatch(lineId)
            statement[StopGradeTable.managedStopId] = managedId
        }
        statement.toExecutable().execute(TransactionManager.current())
    }

    /** 등급표에서 관리 대상 정류장에 이은 줄의 등급 */
    fun findGradesByManagedStopIds(tableId: UUID, managedStopIds: Collection<UUID>): Map<UUID, String> =
        managedStopIds.distinct().chunked(LOOKUP_CHUNK).flatMap { chunk ->
            StopGradeTable.select(StopGradeTable.managedStopId, StopGradeTable.grade)
                .where { (StopGradeTable.gradeTableId eq tableId) and (StopGradeTable.managedStopId inList chunk) }
                .mapNotNull { row ->
                    val managedId = row[StopGradeTable.managedStopId]
                    val grade = row[StopGradeTable.grade]
                    if (managedId == null || grade == null) null else managedId to grade
                }
        }.toMap()

    /** 등급표에서 정류장 코드가 같은 줄 */
    fun findLinesByArsNos(tableId: UUID, arsNos: Collection<String>): List<CandidateLine> =
        arsNos.distinct().chunked(LOOKUP_CHUNK).flatMap { chunk ->
            StopGradeTable.selectAll()
                .where { (StopGradeTable.gradeTableId eq tableId) and (StopGradeTable.arsNo inList chunk) }
                .orderBy(StopGradeTable.lineNo to SortOrder.ASC)
                .map {
                    CandidateLine(
                        standardStopId = it[StopGradeTable.standardStopId].orEmpty(),
                        arsNo = it[StopGradeTable.arsNo].orEmpty(),
                        stopName = it[StopGradeTable.stopName].orEmpty(),
                        managedStopId = it[StopGradeTable.managedStopId],
                    )
                }
        }

    private fun toView(row: ResultRow, rowCount: Int) = GradeTableView(
        id = row[GradeTableTable.id].value,
        baseDate = row[GradeTableTable.baseDate],
        status = row[GradeTableTable.status],
        declaredCount = row[GradeTableTable.declaredCount],
        rowCount = rowCount,
        memo = row[GradeTableTable.memo],
        createdAt = row[GradeTableTable.createdAt],
        activatedAt = row[GradeTableTable.activatedAt],
    )
}

/** 저장된 등급표 줄. 값은 파일의 글자 그대로다 */
data class GradeLine(
    val lineNo: Int,
    val standardStopId: String?,
    val arsNo: String?,
    val stopName: String?,
    val grade: String?,
)

/** 정류장 코드로 찾은 등급표 줄 */
data class CandidateLine(
    val standardStopId: String,
    val arsNo: String,
    val stopName: String,
    val managedStopId: UUID?,
)
