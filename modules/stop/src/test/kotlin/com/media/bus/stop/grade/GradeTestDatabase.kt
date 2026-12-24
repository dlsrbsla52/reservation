package com.media.bus.stop.grade

import com.media.bus.stop.dto.request.SimpleStopCreateRequest
import com.media.bus.stop.entity.StopEntity
import com.media.bus.stop.entity.StopTable
import com.media.bus.stop.entity.enums.StopType
import com.media.bus.stop.grade.dto.GradeTableRow
import com.media.bus.stop.grade.entity.GradeTableTable
import com.media.bus.stop.grade.entity.ManagedStopTable
import com.media.bus.stop.grade.entity.StopGradeTable
import com.media.bus.stop.grade.entity.enums.GradeTableStatus
import com.media.bus.stop.grade.entity.enums.ManagedStopStatus
import com.media.bus.stop.grade.repository.GradeTableRepository
import com.media.bus.stop.grade.repository.ManagedStopRepository
import com.media.bus.stop.grade.service.ManagedStopQueryService
import com.media.bus.stop.grade.service.RouteFileImportService
import com.media.bus.stop.grade.service.StopGradeService
import com.media.bus.stop.region.entity.RegionTable
import com.media.bus.stop.region.repository.RegionRepository
import com.media.bus.stop.region.service.RegionService
import com.media.bus.stop.repository.StopRepository
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.*
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.time.LocalDate
import java.util.*

/** 등급표와 관리 대상 정류장 테스트가 쓰는 H2 DB와 서비스. 테스트 클래스마다 따로 만들고 테스트마다 비운다 */
class GradeTestDatabase {

    private val database = Database.connect(
        "jdbc:h2:mem:grade_${UUID.randomUUID().toString().take(8)};MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        driver = "org.h2.Driver",
    )

    val adminId: UUID = UUID.randomUUID()
    val importService = RouteFileImportService(StopRepository())
    val gradeService = StopGradeService(GradeTableRepository(), ManagedStopRepository(), StopRepository())
    val queryService = ManagedStopQueryService(ManagedStopRepository(), GradeTableRepository(), RegionService(RegionRepository()))

    init {
        transaction(database) {
            exec("CREATE SCHEMA IF NOT EXISTS stop")
            exec("CREATE ALIAS IF NOT EXISTS pg_advisory_xact_lock FOR 'java.lang.Math.abs(long)'")
            SchemaUtils.create(StopTable, RegionTable, ManagedStopTable, GradeTableTable, StopGradeTable)
        }
    }

    fun <T> tx(block: () -> T): T = transaction(database) { block() }

    fun clear() = tx {
        StopGradeTable.deleteAll()
        ManagedStopTable.deleteAll()
        GradeTableTable.deleteAll()
        StopTable.deleteAll()
        RegionTable.deleteAll()
    }

    /** 정류장을 저장하고 PK를 돌려준다 */
    fun saveStop(
        stopId: String,
        arsNo: String?,
        name: String = "테스트 정류장",
    ): UUID = tx {
        StopEntity.createFromRequest(SimpleStopCreateRequest(stopId, name, "127.0", "37.5", arsNo, StopType.CENTER_LANE), adminId).id.value
    }

    /** 등급표를 만들고 줄을 1,000줄씩 올린다. 올린다고 밝힌 줄 수를 따로 주지 않으면 실제 줄 수와 같다 */
    fun draftTable(
        rows: List<GradeTableRow>,
        declaredCount: Int = rows.size,
        baseDate: LocalDate = BASE_DATE,
    ): UUID {
        val id = tx { gradeService.create(baseDate, declaredCount, null, adminId).id }
        rows.chunked(MAX_ROWS).forEach { chunk -> tx { gradeService.appendRows(id, chunk) } }

        return id
    }

    /** 등급표를 만들어 바로 적용하고 등급표 ID를 돌려준다 */
    fun activatedTable(vararg rows: GradeTableRow): UUID {
        val id = draftTable(rows.toList())
        tx { gradeService.activate(id, adminId) }

        return id
    }

    /** 정류장을 등급표 없이 관리 대상으로 직접 저장한다 */
    fun saveManagedStop(stopPk: UUID, managedStatus: ManagedStopStatus = ManagedStopStatus.ACTIVE) = tx {
        ManagedStopTable.insert {
            it[stopId] = stopPk
            it[status] = managedStatus
            it[managedFrom] = BASE_DATE
            it[registeredById] = adminId
        }
    }

    fun changeManagedStatus(stopPk: UUID, managedStatus: ManagedStopStatus) = tx {
        ManagedStopTable.update({ ManagedStopTable.stopId eq stopPk }) { it[status] = managedStatus }
    }

    /** 관리 대상 정류장의 상태. 관리 대상이 아닌 정류장은 맵에 없다 */
    fun managedStatuses(): Map<UUID, ManagedStopStatus> = tx {
        val rows = ManagedStopTable.selectAll().map { it[ManagedStopTable.stopId] to it[ManagedStopTable.status] }
        check(rows.map { it.first }.toSet().size == rows.size)
        rows.toMap()
    }

    /** 등급표의 상태 */
    fun tableStatuses(): Map<UUID, GradeTableStatus> = tx {
        GradeTableTable.selectAll().associate { it[GradeTableTable.id].value to it[GradeTableTable.status] }
    }

    companion object {

        const val MAX_ROWS = 1_000
        val BASE_DATE: LocalDate = LocalDate.of(2026, 12, 1)

        /** 등급표의 한 줄. 값을 주지 않으면 줄 번호로 정류장 ID와 코드를 지어낸다 */
        fun gradeRow(
            lineNo: Int,
            stopId: String? = standardId(lineNo),
            arsNo: String? = arsNo(lineNo),
            name: String? = "테스트 정류장",
            grade: String? = "A",
        ) = GradeTableRow(lineNo, stopId, arsNo, name, grade)

        /** 번호로 지어낸 9자리 정류장 ID */
        fun standardId(number: Int): String = "%09d".format(900_000_000 + number)

        /** 번호로 지어낸 5자리 정류장 코드 */
        fun arsNo(number: Int): String = "%05d".format(90_000 + number)
    }
}
