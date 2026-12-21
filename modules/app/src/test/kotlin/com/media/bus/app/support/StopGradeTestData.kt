package com.media.bus.app.support

import com.media.bus.stop.dto.request.SimpleStopCreateRequest
import com.media.bus.stop.entity.StopEntity
import com.media.bus.stop.entity.StopTable
import com.media.bus.stop.entity.enums.StopType
import com.media.bus.stop.grade.entity.GradeTableTable
import com.media.bus.stop.grade.entity.ManagedStopTable
import com.media.bus.stop.grade.entity.StopGradeTable
import com.media.bus.stop.grade.entity.enums.GradeTableStatus
import com.media.bus.stop.grade.entity.enums.ManagedStopStatus
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteAll
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.selectAll
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

private val nextNumber = AtomicInteger(Random.nextInt(50_000_000))

/** 지어낸 정류장. 번호가 테스트마다 달라 같은 DB를 쓰는 다른 테스트와 겹치지 않는다 */
data class TestStop(
    val stopId: String,
    val arsNo: String?,
    val name: String,
)

/** 겹치지 않는 정류장 값을 지어낸다 */
fun newTestStop(name: String): TestStop {
    val number = nextNumber.incrementAndGet()

    return TestStop("%09d".format(900_000_000 + number), "%05d".format(number % 100_000), name)
}

/** 등급표와 관리 대상 정류장을 모두 비운다. 적용 중인 등급표는 DB에 하나뿐이라 테스트마다 비우고 시작한다. 트랜잭션 안에서 부른다 */
fun clearGradeTables() {
    StopGradeTable.deleteAll()
    ManagedStopTable.deleteAll()
    GradeTableTable.deleteAll()
}

/** 정류장을 저장하고 PK를 돌려준다. 트랜잭션 안에서 부른다 */
fun TestStop.save(
    longitude: String = "127.0",
    latitude: String = "37.5",
    type: StopType = StopType.CENTER_LANE,
): UUID = StopEntity.createFromRequest(SimpleStopCreateRequest(stopId, name, longitude, latitude, arsNo, type), UUID.randomUUID()).id.value

/** 정류장을 관리 대상으로 저장한다. 트랜잭션 안에서 부른다 */
fun saveManagedStop(
    stopPk: UUID,
    managedStatus: ManagedStopStatus = ManagedStopStatus.ACTIVE,
    region: String? = null,
) {
    ManagedStopTable.insert {
        it[stopId] = stopPk
        it[status] = managedStatus
        it[managedFrom] = LocalDate.of(2026, 12, 1)
        it[regionCode] = region
        it[registeredById] = UUID.randomUUID()
    }
}

/** 관리 대상 정류장들에 등급을 매긴 등급표를 저장한다. 트랜잭션 안에서 부른다 */
fun saveGradeTable(tableStatus: GradeTableStatus, vararg grades: Pair<TestStop, String>): UUID {
    val tableId = GradeTableTable.insertAndGetId {
        it[baseDate] = LocalDate.of(2026, 12, 1)
        it[status] = tableStatus
        it[declaredCount] = grades.size
        it[createdBy] = UUID.randomUUID()
        it[activatedBy] = UUID.randomUUID().takeIf { tableStatus != GradeTableStatus.DRAFT }
        it[activatedAt] = OffsetDateTime.now().takeIf { tableStatus != GradeTableStatus.DRAFT }
    }.value
    grades.forEachIndexed { index, (stop, gradeName) ->
        StopGradeTable.insert {
            it[gradeTableId] = tableId
            it[lineNo] = index + 1
            it[standardStopId] = stop.stopId
            it[arsNo] = stop.arsNo
            it[stopName] = stop.name
            it[grade] = gradeName
            it[managedStopId] = managedIdOf(stop).takeIf { tableStatus != GradeTableStatus.DRAFT }
        }
    }

    return tableId
}

private fun managedIdOf(stop: TestStop): UUID? {
    val stopPk = StopEntity.find { StopTable.stopId eq stop.stopId }.firstOrNull()?.id?.value ?: return null

    return ManagedStopTable.selectAll().where { ManagedStopTable.stopId eq stopPk }.firstOrNull()?.get(ManagedStopTable.id)?.value
}
