package com.media.bus.stop.grade

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.stop.grade.GradeTestDatabase.Companion.arsNo
import com.media.bus.stop.grade.GradeTestDatabase.Companion.gradeRow
import com.media.bus.stop.grade.GradeTestDatabase.Companion.standardId
import com.media.bus.stop.grade.dto.GradeActivateResult
import com.media.bus.stop.grade.entity.enums.GradeTableStatus
import com.media.bus.stop.grade.entity.enums.ManagedStopStatus
import com.media.bus.stop.result.StopResult
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.util.*

/** 등급표를 적용할 때의 상태 변화와 관리 대상 정류장 등록을 H2로 확인한다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("등급표 적용")
class StopGradeActivationSpecTest {

    private val db = GradeTestDatabase()

    @BeforeEach
    fun clear() {
        db.clear()
    }

    @Test
    fun `막는 오류가 하나라도 있으면 S0025이고 상태와 관리 대상이 그대로다`() {
        val stop = db.saveStop(standardId(1), arsNo(1))
        db.saveStop(standardId(2), arsNo(2))
        val current = db.activatedTable(gradeRow(1))
        val good = gradeRow(2)
        val blocked = mapOf(
            "ROW_COUNT_MISMATCH" to db.draftTable(listOf(good), declaredCount = 2),
            "INVALID_STOP_ID" to db.draftTable(listOf(good, gradeRow(3, stopId = "90000003"))),
            "INVALID_ARS_NO" to db.draftTable(listOf(good, gradeRow(3, arsNo = "9000A"))),
            "UNKNOWN_GRADE" to db.draftTable(listOf(good, gradeRow(3, grade = "C"))),
            "DUPLICATED_STOP_ID" to db.draftTable(listOf(good, gradeRow(3, stopId = standardId(2)))),
        )

        blocked.forEach { (type, table) ->
            assertNotActivatable(table, type)
            assertThat(db.tableStatuses().getValue(table)).describedAs(type).isEqualTo(GradeTableStatus.DRAFT)
        }

        assertThat(db.tableStatuses().getValue(current)).isEqualTo(GradeTableStatus.CURRENT)
        assertThat(db.managedStatuses().keys).containsExactly(stop)
    }

    @Test
    fun `적용하면 CURRENT가 되고 이전 것은 RETIRED가 되어 CURRENT는 언제나 하나다`() {
        val first = db.draftTable(listOf(gradeRow(1)))
        val second = db.draftTable(listOf(gradeRow(1)))
        val third = db.draftTable(listOf(gradeRow(1)))

        activate(first)
        assertThat(statusesOf(first, second, third)).containsExactly(GradeTableStatus.CURRENT, GradeTableStatus.DRAFT, GradeTableStatus.DRAFT)

        activate(second)
        assertThat(statusesOf(first, second, third)).containsExactly(GradeTableStatus.RETIRED, GradeTableStatus.CURRENT, GradeTableStatus.DRAFT)

        activate(third)
        assertThat(statusesOf(first, second, third))
            .containsExactly(GradeTableStatus.RETIRED, GradeTableStatus.RETIRED, GradeTableStatus.CURRENT)
        assertThat(db.tx { db.gradeService.findAll() }.associate { it.id to (it.activatedAt != null) }.values).containsOnly(true)
    }

    @Test
    fun `정류장 ID와 코드가 모두 맞는 정류장만 관리 대상으로 등록한다`() {
        val matched = db.saveStop(standardId(1), arsNo(1))
        val renamed = db.saveStop(standardId(2), arsNo(2), "DB 이름")
        db.saveStop(standardId(3), arsNo(30))
        db.saveStop(standardId(4), null)
        db.saveStop(standardId(9), arsNo(9))
        val table = db.draftTable((1..5).map { gradeRow(it) })

        val result = activate(table)

        assertThat(db.managedStatuses())
            .containsExactlyInAnyOrderEntriesOf(mapOf(matched to ManagedStopStatus.ACTIVE, renamed to ManagedStopStatus.ACTIVE))
        assertThat(result.registeredCount to result.unregisteredCount).isEqualTo(2 to 3)
    }

    @Test
    fun `같은 번호를 쓰는 정류장이 둘이면 등급표의 정류장 ID와 같은 곳만 등록한다`() {
        val listed = db.saveStop(standardId(1), arsNo(1))
        db.saveStop(standardId(2), arsNo(1))

        activate(db.draftTable(listOf(gradeRow(1), gradeRow(3, arsNo = arsNo(1)))))

        assertThat(db.managedStatuses().keys).containsExactly(listed)
    }

    @Test
    fun `같은 번호를 쓰는 두 정류장이 모두 등급표에 있으면 각각 자기 등급으로 등록한다`() {
        val first = db.saveStop(standardId(1), arsNo(1))
        val second = db.saveStop(standardId(2), arsNo(1))

        activate(db.draftTable(listOf(gradeRow(1, grade = "SSA"), gradeRow(2, arsNo = arsNo(1), grade = "B"))))

        val infos = db.tx { db.queryService.findInfoByIds(listOf(first, second)) }
        assertThat(infos.mapValues { it.value.grade?.name }).containsExactlyInAnyOrderEntriesOf(mapOf(first to "SSA", second to "B"))
    }

    @Test
    fun `4자리로 올린 코드는 0을 채워 DB의 코드와 비교한다`() {
        val stop = db.saveStop(standardId(1), "09001")

        activate(db.draftTable(listOf(gradeRow(1, arsNo = "9001"))))

        assertThat(db.managedStatuses().keys).containsExactly(stop)
    }

    @Test
    fun `적용 중인 등급표를 다시 적용하면 그사이 DB에 생긴 정류장만 더 등록한다`() {
        val existing = db.saveStop(standardId(1), arsNo(1))
        val table = db.draftTable((1..3).map { gradeRow(it) })
        val first = activate(table)
        val added = db.saveStop(standardId(2), arsNo(2))

        val second = activate(table)

        assertThat(first.registeredCount to first.unregisteredCount).isEqualTo(1 to 2)
        assertThat(second.registeredCount to second.unregisteredCount).isEqualTo(1 to 1)
        assertThat(db.managedStatuses().keys).containsExactlyInAnyOrder(existing, added)
        assertThat(db.tableStatuses()).containsExactlyInAnyOrderEntriesOf(mapOf(table to GradeTableStatus.CURRENT))
        assertThat(db.tx { db.queryService.findInfoByIds(listOf(existing, added)) }.values).hasSize(2).allMatch { it.bookable }
    }

    @Test
    fun `달라진 것 없이 두 번 적용하면 두 번째는 0곳을 등록하고 관리 대상이 늘지 않는다`() {
        val stops = (1..2).map { db.saveStop(standardId(it), arsNo(it)) }
        val table = db.draftTable((1..2).map { gradeRow(it) })
        activate(table)

        val second = activate(table)

        assertThat(second.registeredCount to second.unregisteredCount).isEqualTo(0 to 0)
        assertThat(db.managedStatuses().keys).containsExactlyInAnyOrderElementsOf(stops)
        assertThat(db.tableStatuses().values).containsExactly(GradeTableStatus.CURRENT)
    }

    @Test
    fun `이미 관리 대상인 정류장은 다음 등급표를 적용해도 다시 등록하지 않는다`() {
        val stop = db.saveStop(standardId(1), arsNo(1))
        val added = db.saveStop(standardId(2), arsNo(2))
        db.activatedTable(gradeRow(1))

        val result = activate(db.draftTable(listOf(gradeRow(1), gradeRow(2))))

        assertThat(result.registeredCount to result.unregisteredCount).isEqualTo(1 to 0)
        assertThat(db.managedStatuses().keys).containsExactlyInAnyOrder(stop, added)
    }

    @Test
    fun `지난 등급표를 적용하면 S0025이고 적용 중인 등급표가 그대로다`() {
        val retired = db.activatedTable(gradeRow(1))
        val current = db.activatedTable(gradeRow(1))

        assertNotActivatable(retired, "RETIRED")

        assertThat(statusesOf(retired, current)).containsExactly(GradeTableStatus.RETIRED, GradeTableStatus.CURRENT)
    }

    @Test
    fun `관리 안 함이던 정류장이 등급표에 있으면 ACTIVE가 되고 없으면 그대로다`() {
        val listed = db.saveStop(standardId(1), arsNo(1))
        val unlisted = db.saveStop(standardId(2), arsNo(2))
        listOf(listed, unlisted).forEach { db.saveManagedStop(it, ManagedStopStatus.INACTIVE) }

        val result = activate(db.draftTable(listOf(gradeRow(1))))

        assertThat(db.managedStatuses())
            .containsExactlyInAnyOrderEntriesOf(mapOf(listed to ManagedStopStatus.ACTIVE, unlisted to ManagedStopStatus.INACTIVE))
        assertThat(result.registeredCount to result.unregisteredCount).isEqualTo(1 to 0)
    }

    @Test
    fun `적용 중인 등급표를 다시 적용해도 관리 안 함이던 정류장이 ACTIVE가 된다`() {
        val stop = db.saveStop(standardId(1), arsNo(1))
        val table = db.activatedTable(gradeRow(1))
        db.changeManagedStatus(stop, ManagedStopStatus.INACTIVE)

        val result = activate(table)

        assertThat(db.managedStatuses()).containsExactlyInAnyOrderEntriesOf(mapOf(stop to ManagedStopStatus.ACTIVE))
        assertThat(result.registeredCount).isEqualTo(1)
    }

    private fun activate(table: UUID): GradeActivateResult = db.tx { db.gradeService.activate(table, db.adminId) }

    private fun statusesOf(vararg tables: UUID): List<GradeTableStatus> = db.tableStatuses().let { statuses -> tables.map(statuses::getValue) }

    private fun assertNotActivatable(table: UUID, description: String) {
        assertThatThrownBy { activate(table) }
            .describedAs(description)
            .isInstanceOf(BusinessException::class.java)
            .extracting("result").isEqualTo(StopResult.GRADE_TABLE_NOT_ACTIVATABLE)
    }
}
