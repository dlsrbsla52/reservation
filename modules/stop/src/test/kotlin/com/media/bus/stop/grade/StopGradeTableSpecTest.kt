package com.media.bus.stop.grade

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.stop.grade.GradeTestDatabase.Companion.BASE_DATE
import com.media.bus.stop.grade.GradeTestDatabase.Companion.arsNo
import com.media.bus.stop.grade.GradeTestDatabase.Companion.gradeRow
import com.media.bus.stop.grade.GradeTestDatabase.Companion.standardId
import com.media.bus.stop.grade.dto.GradeBlockingError
import com.media.bus.stop.grade.dto.GradeReport
import com.media.bus.stop.grade.dto.GradeStopIssue
import com.media.bus.stop.grade.dto.GradeTableRow
import com.media.bus.stop.grade.entity.StopGradeTable
import com.media.bus.stop.grade.entity.enums.GradeErrorType
import com.media.bus.stop.grade.entity.enums.GradeTableStatus
import com.media.bus.stop.grade.entity.enums.SalesGrade
import com.media.bus.stop.result.StopResult
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.util.*

/** 등급표를 만들고 줄을 올리고 확인하고 지우는 규칙을 H2로 확인한다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("등급표 올리기와 확인")
class StopGradeTableSpecTest {

    private val db = GradeTestDatabase()

    @BeforeEach
    fun clear() {
        db.clear()
    }

    @Nested
    @DisplayName("만들기와 목록")
    inner class CreateAndList {

        @Test
        fun `새 등급표는 줄이 없는 준비 중 상태다`() {
            val created = db.tx { db.gradeService.create(BASE_DATE, 7, "12월 등급표", db.adminId) }

            assertThat(created.status).isEqualTo(GradeTableStatus.DRAFT)
            assertThat(created.baseDate to created.memo).isEqualTo(BASE_DATE to "12월 등급표")
            assertThat(created.declaredCount to created.rowCount).isEqualTo(7 to 0)
            assertThat(created.activatedAt).isNull()
            assertThat(db.tx { db.gradeService.findAll() }.map { it.id }).containsExactly(created.id)
        }

        @Test
        fun `목록은 나중에 만든 등급표가 먼저이고 저장된 줄 수를 준다`() {
            val older = db.draftTable(listOf(gradeRow(1)))
            val newer = db.draftTable(listOf(gradeRow(1), gradeRow(2)), baseDate = BASE_DATE.plusMonths(1))

            assertThat(db.tx { db.gradeService.findAll() }.map { it.id to it.rowCount }).containsExactly(newer to 2, older to 1)
        }
    }

    @Nested
    @DisplayName("줄 올리기")
    inner class AppendRows {

        @Test
        fun `나눠 올리면 받은 줄 수와 지금까지 저장된 줄 수를 돌려준다`() {
            val table = db.draftTable(emptyList(), declaredCount = 3)

            val first = append(table, gradeRow(1), gradeRow(2))
            val second = append(table, gradeRow(3))

            assertThat(first.receivedCount to first.rowCount).isEqualTo(2 to 2)
            assertThat(second.receivedCount to second.rowCount).isEqualTo(1 to 3)
        }

        @Test
        fun `같은 줄 번호를 다시 올리면 새 값으로 덮어쓰고 줄 수가 늘지 않는다`() {
            val table = db.draftTable(listOf(gradeRow(1, grade = "A"), gradeRow(2, grade = "A")))

            val again = append(table, gradeRow(2, grade = "SSA"), gradeRow(3, grade = "B"))

            assertThat(again.receivedCount to again.rowCount).isEqualTo(2 to 3)
            assertThat(report(table).countsByGrade)
                .containsExactlyInAnyOrderEntriesOf(mapOf(SalesGrade.SSA to 1, SalesGrade.SA to 0, SalesGrade.A to 1, SalesGrade.B to 1))
        }

        @Test
        fun `같은 줄 번호라도 다른 등급표의 줄은 건드리지 않는다`() {
            val first = db.draftTable(listOf(gradeRow(1, grade = "SSA")))
            val second = db.draftTable(listOf(gradeRow(1, grade = "B")))

            append(second, gradeRow(1, grade = "SA"))

            assertThat(report(first).countsByGrade.getValue(SalesGrade.SSA)).isEqualTo(1)
            assertThat(report(second).countsByGrade.getValue(SalesGrade.SA)).isEqualTo(1)
        }

        @Test
        fun `적용 중이거나 지난 등급표에는 S0024로 올릴 수 없다`() {
            val retired = db.activatedTable(gradeRow(1))
            val current = db.activatedTable(gradeRow(1))

            listOf(current, retired).forEach { table ->
                assertRejected(StopResult.GRADE_TABLE_NOT_DRAFT) { append(table, gradeRow(2)) }
                assertThat(report(table).table.rowCount).isEqualTo(1)
            }
        }

        @Test
        fun `빈 목록과 1000줄을 넘는 목록은 S0026이고 저장하지 않으며 1000줄은 받는다`() {
            val table = db.draftTable(emptyList(), declaredCount = 1_000)

            assertRejected(StopResult.INVALID_IMPORT_ROW_COUNT) { append(table) }
            assertRejected(StopResult.INVALID_IMPORT_ROW_COUNT) { append(table, *gradeRows(1..1_001)) }
            assertThat(report(table).table.rowCount).isZero()

            val accepted = append(table, *gradeRows(1..1_000))
            assertThat(accepted.receivedCount to accepted.rowCount).isEqualTo(1_000 to 1_000)
        }

        @Test
        fun `저장 칸보다 긴 값도 받아 두고 형식 오류로 보고한다`() {
            val table = db.draftTable(
                listOf(
                    gradeRow(1, stopId = "9".repeat(300)),
                    gradeRow(2, arsNo = "9".repeat(300)),
                    gradeRow(3, grade = "S".repeat(300)),
                    gradeRow(4, name = "가".repeat(300)),
                ),
            )

            val report = report(table)
            assertThat(report.table.rowCount).isEqualTo(4)
            assertThat(report.blockingErrors.map { it.type to it.lineNo }).containsExactlyInAnyOrder(
                GradeErrorType.INVALID_STOP_ID to 1,
                GradeErrorType.INVALID_ARS_NO to 2,
                GradeErrorType.UNKNOWN_GRADE to 3,
            )
        }
    }

    @Nested
    @DisplayName("없는 등급표와 지우기")
    inner class MissingAndDelete {

        @Test
        fun `없는 등급표에 줄을 올리거나 확인하거나 적용하거나 지우면 S0023이다`() {
            val missing = UUID.randomUUID()

            assertRejected(StopResult.GRADE_TABLE_NOT_FOUND) { append(missing, gradeRow(1)) }
            assertRejected(StopResult.GRADE_TABLE_NOT_FOUND) { report(missing) }
            assertRejected(StopResult.GRADE_TABLE_NOT_FOUND) { db.tx { db.gradeService.activate(missing, db.adminId) } }
            assertRejected(StopResult.GRADE_TABLE_NOT_FOUND) { db.tx { db.gradeService.delete(missing) } }
        }

        @Test
        fun `준비 중인 등급표를 지우면 그 줄도 함께 지워지고 다른 등급표는 남는다`() {
            val kept = db.draftTable(listOf(gradeRow(1)))
            val table = db.draftTable(listOf(gradeRow(1), gradeRow(2)))

            val deleted = db.tx { db.gradeService.delete(table) }

            assertThat(deleted.id).isEqualTo(table)
            assertThat(db.tx { db.gradeService.findAll() }.map { it.id to it.rowCount }).containsExactly(kept to 1)
            assertThat(db.tx { StopGradeTable.selectAll().where { StopGradeTable.gradeTableId eq table }.count() }).isZero()
        }

        @Test
        fun `적용 중이거나 지난 등급표는 S0024로 지울 수 없다`() {
            val retired = db.activatedTable(gradeRow(1))
            val current = db.activatedTable(gradeRow(1))

            assertRejected(StopResult.GRADE_TABLE_NOT_DRAFT) { db.tx { db.gradeService.delete(current) } }
            assertRejected(StopResult.GRADE_TABLE_NOT_DRAFT) { db.tx { db.gradeService.delete(retired) } }
            assertThat(db.tableStatuses()).containsOnlyKeys(current, retired)
        }
    }

    @Nested
    @DisplayName("보고서의 등급별 수와 막는 오류")
    inner class BlockingErrors {

        @Test
        fun `오류가 없으면 등급별 수를 네 등급 모두 담고 적용할 수 있다고 답한다`() {
            val table = db.draftTable(listOf(gradeRow(1, grade = "SSA"), gradeRow(2, grade = "B"), gradeRow(3, grade = "B")))

            val report = report(table)

            assertThat(report.countsByGrade)
                .containsExactlyInAnyOrderEntriesOf(mapOf(SalesGrade.SSA to 1, SalesGrade.SA to 0, SalesGrade.A to 0, SalesGrade.B to 2))
            assertThat(report.blockingErrorCount).isZero()
            assertThat(report.blockingErrors).isEmpty()
            assertThat(report.canActivate).isTrue()
            assertThat(listOf(report.table.id, report.table.status, report.table.declaredCount, report.table.rowCount))
                .containsExactly(table, GradeTableStatus.DRAFT, 3, 3)
        }

        @Test
        fun `정류장 코드 4자리는 형식 오류가 아니다`() {
            val report = report(db.draftTable(listOf(gradeRow(1, arsNo = "9001"))))

            assertThat(report.blockingErrorCount).isZero()
        }

        @Test
        fun `올린 줄 수가 밝힌 줄 수보다 적거나 많으면 ROW_COUNT_MISMATCH이고 줄 값이 비어 있다`() {
            listOf(1, 3).forEach { declared ->
                val report = report(db.draftTable(listOf(gradeRow(1), gradeRow(2)), declaredCount = declared))

                assertThat(report.blockingErrorCount).isEqualTo(1)
                val error = report.blockingErrors.single()
                assertThat(listOf(error.type, error.lineNo, error.stopId, error.arsNo, error.stopName))
                    .containsExactly(GradeErrorType.ROW_COUNT_MISMATCH, null, null, null, null)
                assertThat(report.canActivate).isFalse()
            }
        }

        @Test
        fun `정류장 ID가 없거나 숫자 9자리가 아니면 INVALID_STOP_ID다`() {
            val rows = listOf(null, "90000001", "9000000011", "90000000A").mapIndexed { index, stopId -> gradeRow(index + 1, stopId = stopId) }

            assertOnlyErrors(rows, GradeErrorType.INVALID_STOP_ID)
        }

        @Test
        fun `정류장 코드가 없거나 숫자가 아니거나 5자리를 넘으면 INVALID_ARS_NO다`() {
            val rows = listOf(null, "9000A", "900011").mapIndexed { index, arsNo -> gradeRow(index + 1, arsNo = arsNo) }

            assertOnlyErrors(rows, GradeErrorType.INVALID_ARS_NO)
        }

        @Test
        fun `등급이 없거나 네 등급이 아니면 UNKNOWN_GRADE이고 등급별 수에 넣지 않는다`() {
            val rows = listOf(null, "", "S", "C").mapIndexed { index, grade -> gradeRow(index + 1, grade = grade) }

            val report = assertOnlyErrors(rows, GradeErrorType.UNKNOWN_GRADE)

            assertThat(report.countsByGrade.values).hasSize(4).containsOnly(0)
        }

        @Test
        fun `같은 정류장 ID가 두 줄에 있으면 코드가 달라도 DUPLICATED_STOP_ID다`() {
            val report = report(db.draftTable(listOf(gradeRow(1), gradeRow(2), gradeRow(3, stopId = standardId(1)))))

            assertThat(report.blockingErrorCount).isPositive()
            assertThat(report.blockingErrors.map { it.type to it.stopId }.toSet())
                .containsExactly(GradeErrorType.DUPLICATED_STOP_ID to standardId(1))
            assertThat(report.canActivate).isFalse()
        }

        @Test
        fun `정류장 ID가 다르면 정류장 코드가 같아도 막지 않는다`() {
            val report = report(db.draftTable(listOf(gradeRow(1), gradeRow(2, arsNo = arsNo(1)))))

            assertThat(report.blockingErrorCount).isZero()
            assertThat(report.canActivate).isTrue()
        }

        @Test
        fun `다섯 가지 막는 오류가 함께 있으면 모두 나온다`() {
            val rows = listOf(
                gradeRow(1, stopId = "1"),
                gradeRow(2, arsNo = "코드"),
                gradeRow(3, grade = "D"),
                gradeRow(4),
                gradeRow(5, stopId = standardId(4)),
            )

            val report = report(db.draftTable(rows, declaredCount = 9))

            assertThat(report.blockingErrors.map { it.type }.toSet()).containsExactlyInAnyOrderElementsOf(GradeErrorType.entries)
            assertThat(report.canActivate).isFalse()
        }

        @Test
        fun `막는 오류 목록은 200건에서 잘려도 개수는 전체다`() {
            val report = report(db.draftTable((1..201).map { gradeRow(it, stopId = "틀림$it") }))

            assertThat(report.blockingErrors).hasSize(200)
            assertThat(report.blockingErrorCount).isEqualTo(201)
        }

        @Test
        fun `적용 중인 등급표는 다시 적용할 수 있고 지난 등급표는 적용할 수 없다고 답한다`() {
            val retired = db.activatedTable(gradeRow(1))
            val current = db.activatedTable(gradeRow(1))

            assertThat(report(current).canActivate).isTrue()
            assertThat(report(retired).canActivate).isFalse()
        }

        private fun assertOnlyErrors(rows: List<GradeTableRow>, type: GradeErrorType): GradeReport {
            val report = report(db.draftTable(rows))

            assertThat(report.blockingErrorCount).isEqualTo(rows.size)
            assertThat(report.blockingErrors.map(::errorLine))
                .containsExactlyInAnyOrderElementsOf(rows.map { listOf(type, it.lineNo, it.stopId, it.arsNo, it.stopName) })
            assertThat(report.canActivate).isFalse()

            return report
        }

        private fun errorLine(error: GradeBlockingError): List<Any?> =
            listOf(error.type, error.lineNo, error.stopId, error.arsNo, error.stopName)
    }

    @Nested
    @DisplayName("보고서의 DB 정류장과 다른 점")
    inner class StopIssues {

        @Test
        fun `DB에 없는 것과 코드가 다른 것과 이름만 다른 것을 나눠 보여 주고 적용은 막지 않는다`() {
            db.saveStop(standardId(1), arsNo(1), "같은 이름")
            db.saveStop(standardId(3), arsNo(30), "코드가 다른 곳")
            db.saveStop(standardId(4), arsNo(4), "DB 이름")
            db.saveStop(standardId(5), null, "번호가 빈 곳")
            val table = db.draftTable(
                listOf(
                    gradeRow(1, name = "같은 이름"),
                    gradeRow(2, name = "없는 곳"),
                    gradeRow(3, name = "코드도 이름도 다름"),
                    gradeRow(4, name = "등급표 이름"),
                    gradeRow(5, name = "번호가 빈 곳"),
                ),
            )

            val report = report(table)

            assertThat(report.missingStops).containsExactly(GradeStopIssue(standardId(2), arsNo(2), "없는 곳", null, null))
            assertThat(report.codeMismatches).containsExactlyInAnyOrder(
                GradeStopIssue(standardId(3), arsNo(3), "코드도 이름도 다름", arsNo(30), "코드가 다른 곳"),
                GradeStopIssue(standardId(5), arsNo(5), "번호가 빈 곳", null, "번호가 빈 곳"),
            )
            assertThat(report.nameDifferences).containsExactly(GradeStopIssue(standardId(4), arsNo(4), "등급표 이름", arsNo(4), "DB 이름"))
            assertThat(listOf(report.missingCount, report.codeMismatchCount, report.nameDifferenceCount)).containsExactly(1, 2, 1)
            assertThat(report.blockingErrorCount).isZero()
            assertThat(report.canActivate).isTrue()
        }

        @Test
        fun `4자리로 올린 코드는 0을 채운 DB의 코드와 같다고 본다`() {
            db.saveStop(standardId(1), "09001")

            val report = report(db.draftTable(listOf(gradeRow(1, arsNo = "9001"))))

            assertThat(listOf(report.missingCount, report.codeMismatchCount, report.nameDifferenceCount)).containsOnly(0)
        }

        @Test
        fun `정류장 ID가 DB에 없으면 같은 코드를 쓰는 다른 정류장이 있어도 DB에 없는 정류장이다`() {
            db.saveStop(standardId(1), arsNo(1))

            val report = report(db.draftTable(listOf(gradeRow(2, arsNo = arsNo(1)))))

            assertThat(report.missingStops.map { it.stopId to it.currentStopName }).containsExactly(standardId(2) to null)
            assertThat(report.codeMismatchCount to report.nameDifferenceCount).isEqualTo(0 to 0)
        }

        @Test
        fun `세 목록은 200건에서 잘려도 개수는 전체다`() {
            val mismatched = 1_001..1_201
            val renamed = 2_001..2_201
            mismatched.forEach { db.saveStop(standardId(it), arsNo(it + 5_000)) }
            renamed.forEach { db.saveStop(standardId(it), arsNo(it), "DB 이름") }

            val report = report(db.draftTable(listOf(1..201, mismatched, renamed).flatMap { gradeRows(it).toList() }))

            assertThat(listOf(report.missingStops, report.codeMismatches, report.nameDifferences).map { it.size }).containsOnly(200)
            assertThat(listOf(report.missingCount, report.codeMismatchCount, report.nameDifferenceCount)).containsOnly(201)
        }
    }

    private fun gradeRows(numbers: IntRange): Array<GradeTableRow> = numbers.map { gradeRow(it) }.toTypedArray()

    private fun append(table: UUID, vararg rows: GradeTableRow) = db.tx { db.gradeService.appendRows(table, rows.toList()) }

    private fun report(table: UUID): GradeReport = db.tx { db.gradeService.report(table) }

    private fun assertRejected(expected: StopResult, block: () -> Unit) {
        assertThatThrownBy { block() }.isInstanceOf(BusinessException::class.java).extracting("result").isEqualTo(expected)
    }
}
