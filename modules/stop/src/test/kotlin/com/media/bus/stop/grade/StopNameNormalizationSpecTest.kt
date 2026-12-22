package com.media.bus.stop.grade

import com.media.bus.stop.entity.StopTable
import com.media.bus.stop.grade.GradeTestDatabase.Companion.BASE_DATE
import com.media.bus.stop.grade.GradeTestDatabase.Companion.gradeRow
import com.media.bus.stop.grade.dto.RouteFileImportResult
import com.media.bus.stop.grade.dto.RouteFileRejectedRow
import com.media.bus.stop.grade.dto.RouteFileStopRow
import com.media.bus.stop.grade.entity.StopGradeTable
import com.media.bus.stop.grade.entity.enums.RouteFileRejectReason
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.util.*

/** 노선정류소와 등급표 올리기가 정류장 이름의 줄바꿈을 없애고 앞뒤 공백(전각·NBSP 포함)을 뺀 뒤 저장하고 길이를 보는지 H2로 확인한다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("정류장 이름 정리")
class StopNameNormalizationSpecTest {

    private val db = GradeTestDatabase()

    @BeforeEach
    fun clear() {
        db.clear()
    }

    @Test
    fun `앞뒤 공백과 가운데 줄바꿈이 있는 이름은 노선정류소와 등급표 모두 줄바꿈을 붙여 저장한다`() {
        val raw = " 테스트\n정류장 1 "

        val imported = importName(raw)

        assertThat(imported.insertedCount).isEqualTo(1)
        assertThat(storedStopName()).isEqualTo("테스트정류장 1")
        assertThat(appendNames(raw)).containsExactly("테스트정류장 1")
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("normalizedNames")
    fun `노선정류소와 등급표는 같은 이름을 같게 정리해 저장한다`(
        case: String,
        raw: String,
        expected: String,
    ) {
        val imported = importName(raw)

        assertThat(imported.insertedCount).describedAs(case).isEqualTo(1)
        assertThat(storedStopName()).describedAs(case).isEqualTo(expected)
        assertThat(appendNames(raw)).describedAs(case).containsExactly(expected)
    }

    @ParameterizedTest(name = "[{index}]")
    @MethodSource("blankNames")
    fun `노선정류소는 정리한 뒤 빈 이름을 빈 이름과 같이 INVALID_NAME으로 넣지 않는다`(raw: String) {
        val imported = importName(raw)

        assertThat(imported.insertedCount).isZero()
        assertThat(imported.rejected).containsExactly(RouteFileRejectedRow(STOP_ID, RouteFileRejectReason.INVALID_NAME))
        assertThat(storedStopName()).isNull()
    }

    @Test
    fun `등급표는 정리한 뒤 빈 이름을 빈 이름과 똑같이 저장한다`() {
        val stored = appendNames("", *blankNames().toTypedArray())

        assertThat(stored).hasSize(blankNames().size + 1)
        assertThat(stored.toSet()).containsExactly(stored.first())
    }

    @Test
    fun `노선정류소는 정리한 뒤 50자면 받고 51자면 INVALID_NAME이다`() {
        val fifty = "가".repeat(30) + "나".repeat(20)

        assertThat(importName("가".repeat(30) + "\n" + "나".repeat(20)).insertedCount).isEqualTo(1)
        assertThat(storedStopName()).isEqualTo(fifty)

        db.clear()
        assertThat(importName(" \u3000" + "가".repeat(50) + "\u00A0\r\n").insertedCount).isEqualTo(1)
        assertThat(storedStopName()).isEqualTo("가".repeat(50))

        db.clear()
        val tooLong = importName("가".repeat(30) + "\r\n" + "나".repeat(21))
        assertThat(tooLong.rejected).containsExactly(RouteFileRejectedRow(STOP_ID, RouteFileRejectReason.INVALID_NAME))
        assertThat(storedStopName()).isNull()
    }

    @Test
    fun `등급표는 정리한 뒤 100자면 그대로 저장하고 넘으면 정리한 이름의 앞 100자를 저장한다`() {
        val stored = appendNames(
            "가".repeat(60) + "\n" + "나".repeat(40),
            "가".repeat(60) + "\r\n" + "나".repeat(41),
            " \u3000" + "가".repeat(100) + "\u00A0\n",
        )

        assertThat(stored).containsExactly("가".repeat(60) + "나".repeat(40), "가".repeat(60) + "나".repeat(40), "가".repeat(100))
    }

    @Test
    fun `노선정류소는 이미 저장된 정류장의 이름을 바꾸지 않는다`() {
        db.saveStop(STOP_ID, ARS_NO, "테스트\n정류장 1")

        val imported = importName(" 테스트정류장 1 ")

        assertThat(imported.insertedCount to imported.existingCount).isEqualTo(0 to 1)
        assertThat(storedStopName()).isEqualTo("테스트\n정류장 1")
    }

    fun normalizedNames(): List<Arguments> = listOf(
        Arguments.of("가운데 LF", "테스트\n정류장 1", "테스트정류장 1"),
        Arguments.of("가운데 CRLF", "테스트\r\n정류장 1", "테스트정류장 1"),
        Arguments.of("가운데 CR", "테스트\r정류장 1", "테스트정류장 1"),
        Arguments.of("가운데 줄바꿈 여러 개", "테\n스\r\n트\r정류장 1", "테스트정류장 1"),
        Arguments.of("줄바꿈 양옆 공백은 남김", "테스트 \n 정류장 1", "테스트  정류장 1"),
        Arguments.of("앞뒤 줄바꿈", "\r\n테스트 정류장 1\n", "테스트 정류장 1"),
        Arguments.of("앞뒤 전각 공백", "\u3000테스트 정류장 1\u3000", "테스트 정류장 1"),
        Arguments.of("앞뒤 NBSP", "\u00A0테스트 정류장 1\u00A0", "테스트 정류장 1"),
        Arguments.of("앞뒤 공백·전각·NBSP·줄바꿈", " \u3000\n\u00A0테스트 정류장 1\r\n \u00A0", "테스트 정류장 1"),
        Arguments.of("가운데 공백 여러 칸", "테스트  정류장 1", "테스트  정류장 1"),
        Arguments.of("가운데 전각 공백", "테스트\u3000정류장 1", "테스트\u3000정류장 1"),
        Arguments.of("가운데 NBSP", "테스트\u00A0정류장 1", "테스트\u00A0정류장 1"),
    )

    fun blankNames(): List<String> = listOf("", "   ", "\n", "\r\n", "\r", "\u3000", "\u00A0", " \r\n\u3000\u00A0\n ")

    private fun importName(name: String): RouteFileImportResult =
        db.tx { db.importService.importStops(listOf(RouteFileStopRow(STOP_ID, ARS_NO, name, "127.0", "37.5")), db.adminId) }

    private fun storedStopName(): String? = db.tx {
        StopTable.selectAll().where { StopTable.stopId eq STOP_ID }.singleOrNull()?.get(StopTable.stopName)
    }

    /** 이름마다 한 줄씩 담은 준비 중 등급표를 올리고 줄 번호순으로 저장된 이름을 돌려준다 */
    private fun appendNames(vararg names: String): List<String?> {
        val tableId: UUID = db.tx { db.gradeService.create(BASE_DATE, names.size, null, db.adminId).id }
        db.tx { db.gradeService.appendRows(tableId, names.mapIndexed { index, name -> gradeRow(index + 1, name = name) }) }

        return db.tx {
            StopGradeTable.selectAll()
                .where { StopGradeTable.gradeTableId eq tableId }
                .orderBy(StopGradeTable.lineNo)
                .map { it[StopGradeTable.stopName] }
        }
    }

    private companion object {

        const val STOP_ID = "900000001"
        const val ARS_NO = "90001"
    }
}
