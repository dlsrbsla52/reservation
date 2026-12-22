package com.media.bus.stop.grade

import com.media.bus.stop.grade.GradeTestDatabase.Companion.arsNo
import com.media.bus.stop.grade.GradeTestDatabase.Companion.gradeRow
import com.media.bus.stop.grade.GradeTestDatabase.Companion.standardId
import com.media.bus.stop.grade.dto.GradeReport
import com.media.bus.stop.grade.dto.GradeStopIssue
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance

/** 등급표 확인 보고가 DB 정류장 이름과 등급표 이름을 같은 정리 규칙으로 견주는지 H2로 확인한다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("등급표 확인의 이름 비교")
class StopGradeReportNameTest {

    private val db = GradeTestDatabase()

    @BeforeEach
    fun clear() {
        db.clear()
    }

    @Test
    fun `DB 이름에 줄바꿈과 앞뒤 공백이 있어도 정리해서 같으면 이름 차이로 보지 않는다`() {
        db.saveStop(standardId(1), arsNo(1), "\u3000테스트\r\n정류장 1\u00A0")

        val report = reportOf(STORED_NAME)

        assertThat(report.nameDifferenceCount).isZero()
        assertThat(report.nameDifferences).isEmpty()
    }

    @Test
    fun `정리해도 다른 이름은 지금처럼 이름 차이로 보고 DB 이름은 그대로 보여 준다`() {
        db.saveStop(standardId(1), arsNo(1), "테스트\n정류장 1")

        val report = reportOf("테스트 정류장 1")

        assertThat(report.nameDifferences).containsExactly(
            GradeStopIssue(standardId(1), arsNo(1), "테스트 정류장 1", arsNo(1), "테스트\n정류장 1"),
        )
        assertThat(report.nameDifferenceCount).isEqualTo(1)
    }

    private fun reportOf(name: String): GradeReport {
        val table = db.draftTable(listOf(gradeRow(1, name = name)))

        return db.tx { db.gradeService.report(table) }
    }

    private companion object {

        const val STORED_NAME = "테스트정류장 1"
    }
}
