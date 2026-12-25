package com.media.bus.stop.grade.repository

import com.media.bus.common.entity.common.UuidV7
import com.media.bus.common.time.SEOUL_ZONE
import com.media.bus.stop.entity.StopTable
import com.media.bus.stop.grade.entity.ManagedStopTable
import com.media.bus.stop.grade.entity.StopGradeTable
import com.media.bus.stop.grade.entity.enums.ManagedStopStatus
import com.media.bus.stop.grade.entity.enums.SalesGrade
import com.media.bus.stop.repository.LOOKUP_CHUNK
import com.media.bus.stop.repository.StopKey
import com.media.bus.stop.repository.stopKeywordPredicate
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.batchInsert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.springframework.stereotype.Repository
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

/** 관리 대상 정류장 저장소 */
@Repository
class ManagedStopRepository {

    /** 정류장 PK로 관리 대상 정류장을 찾는다. 관리 대상이 아닌 정류장은 맵에 없다 */
    fun findByStopPks(stopPks: Collection<UUID>): Map<UUID, ManagedStopRecord> =
        stopPks.distinct().chunked(LOOKUP_CHUNK).flatMap { chunk ->
            ManagedStopTable.select(ManagedStopTable.id, ManagedStopTable.stopId, ManagedStopTable.status, ManagedStopTable.regionCode)
                .where { ManagedStopTable.stopId inList chunk }
                .map {
                    ManagedStopRecord(
                        id = it[ManagedStopTable.id].value,
                        stopPk = it[ManagedStopTable.stopId],
                        status = it[ManagedStopTable.status],
                        regionCode = it[ManagedStopTable.regionCode],
                    )
                }
        }.associateBy { it.stopPk }

    /** 관리 대상 정류장 ID로 정류장 PK를 찾는다 */
    fun findStopPksByIds(ids: Collection<UUID>): Map<UUID, UUID> =
        ids.distinct().chunked(LOOKUP_CHUNK).flatMap { chunk ->
            ManagedStopTable.select(ManagedStopTable.id, ManagedStopTable.stopId)
                .where { ManagedStopTable.id inList chunk }
                .map { it[ManagedStopTable.id].value to it[ManagedStopTable.stopId] }
        }.toMap()

    /** 정류장들을 관리 중(ACTIVE)으로 등록한다 */
    fun insertAll(stopPks: Collection<UUID>, adminId: UUID) {
        if (stopPks.isEmpty()) return

        val today = LocalDate.now(SEOUL_ZONE)
        val now = OffsetDateTime.now(SEOUL_ZONE)
        ManagedStopTable.batchInsert(stopPks, shouldReturnGeneratedValues = false) { stopPk ->
            this[ManagedStopTable.id] = UuidV7.generate()
            this[ManagedStopTable.stopId] = stopPk
            this[ManagedStopTable.status] = ManagedStopStatus.ACTIVE
            this[ManagedStopTable.managedFrom] = today
            this[ManagedStopTable.registeredById] = adminId
            this[ManagedStopTable.createdAt] = now
            this[ManagedStopTable.updatedAt] = now
        }
    }

    /** 관리 안 함이던 정류장을 다시 관리 중으로 바꾼다 */
    fun reactivate(ids: Collection<UUID>) {
        ids.distinct().chunked(LOOKUP_CHUNK).forEach { chunk ->
            ManagedStopTable.update({ ManagedStopTable.id inList chunk }) {
                it[status] = ManagedStopStatus.ACTIVE
                it[updatedAt] = OffsetDateTime.now(SEOUL_ZONE)
            }
        }
    }

    /** 관리 대상 정류장 목록. 현재 등급표의 등급을 붙이고 등급이 없는 정류장도 포함한다 */
    fun findPage(
        currentTableId: UUID?,
        keyword: String?,
        grade: String?,
        page: Int,
        size: Int,
    ): ManagedStopPage<ManagedStopRow> {
        val source = ManagedStopTable
            .join(StopTable, JoinType.INNER, additionalConstraint = { StopTable.id eq ManagedStopTable.stopId })
            .join(
                StopGradeTable,
                JoinType.LEFT,
                additionalConstraint = {
                    (ManagedStopTable.id eq StopGradeTable.managedStopId) and
                        (StopGradeTable.gradeTableId eq (currentTableId ?: NO_TABLE))
                },
            )
        var condition: Op<Boolean> = Op.TRUE
        grade?.let { condition = condition and (StopGradeTable.grade eq it) }
        keyword?.let { condition = condition and stopKeywordPredicate(it) }

        val total = source.selectAll().where { condition }.count()
        val items = source.selectAll()
            .where { condition }
            .orderBy(StopTable.stopName to SortOrder.ASC, StopTable.stopId to SortOrder.ASC)
            .limit(size)
            .offset(page.toLong() * size)
            .map {
                ManagedStopRow(
                    stopPk = it[StopTable.id].value,
                    standardStopId = it[StopTable.stopId],
                    arsNo = it[StopTable.arsNo],
                    stopName = it[StopTable.stopName],
                    grade = it[StopGradeTable.grade],
                    status = it[ManagedStopTable.status],
                    regionCode = it[ManagedStopTable.regionCode],
                )
            }

        return ManagedStopPage(items, total)
    }

    /** 부킹할 수 있는 정류장 목록. 관리 중이고 현재 등급표에 등급이 있는 정류장만 나온다 */
    fun findBookablePage(
        keyword: String?,
        page: Int,
        size: Int,
    ): ManagedStopPage<StopKey> {
        var condition: Op<Boolean> = bookableStopPredicate()
        keyword?.let { condition = condition and stopKeywordPredicate(it) }

        val total = StopTable.selectAll().where { condition }.count()
        val items = StopTable.select(StopTable.id, StopTable.stopId, StopTable.arsNo, StopTable.stopName)
            .where { condition }
            .orderBy(StopTable.stopName to SortOrder.ASC, StopTable.stopId to SortOrder.ASC)
            .limit(size)
            .offset(page.toLong() * size)
            .map { StopKey(it[StopTable.id].value, it[StopTable.stopId], it[StopTable.arsNo], it[StopTable.stopName]) }

        return ManagedStopPage(items, total)
    }

    private companion object {

        val NO_TABLE: UUID = UUID(0L, 0L)
    }
}

/** 관리 대상 정류장 */
data class ManagedStopRecord(
    val id: UUID,
    val stopPk: UUID,
    val status: ManagedStopStatus,
    val regionCode: String?,
) {

    /** 관리 중이고 현재 등급표에 등급이 있으면 부킹할 수 있다. DB에서 거르는 같은 규칙은 bookableStopPredicate다 */
    fun isBookable(currentGrade: SalesGrade?): Boolean = status == ManagedStopStatus.ACTIVE && currentGrade != null
}

/** 관리 대상 정류장과 현재 등급표의 등급 */
data class GradedManagedStop(
    val stop: ManagedStopRecord,
    val grade: SalesGrade?,
)

/** 목록의 한 줄. grade는 현재 등급표의 글자 그대로다 */
data class ManagedStopRow(
    val stopPk: UUID,
    val standardStopId: String,
    val arsNo: String?,
    val stopName: String,
    val grade: String?,
    val status: ManagedStopStatus,
    val regionCode: String?,
)

/** 목록 한 쪽과 전체 수 */
data class ManagedStopPage<T>(
    val items: List<T>,
    val total: Long,
)
