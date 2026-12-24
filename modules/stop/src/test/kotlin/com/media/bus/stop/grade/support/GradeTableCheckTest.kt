package com.media.bus.stop.grade.support

import com.media.bus.stop.grade.dto.GradeStopIssue
import com.media.bus.stop.grade.entity.enums.GradeErrorType
import com.media.bus.stop.grade.repository.GradeLine
import com.media.bus.stop.repository.StopKey
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.util.*

/** 등급표 줄의 형식 검사와 차이 분류를 DB 없이 확인한다. 정류장은 지어낸 값이다 */
@DisplayName("등급표 검사")
class GradeTableCheckTest {

    @Test
    fun `밝힌 줄 수와 같고 모든 줄의 형식이 맞으면 오류가 없다`() {
        assertThat(GradeTableCheck.blockingErrors(2, listOf(line(1), line(2)))).isEmpty()
    }

    @Test
    fun `줄 수가 다르면 줄 값이 빈 오류를 먼저 준다`() {
        val errors = GradeTableCheck.blockingErrors(3, listOf(line(1), line(2, grade = "C")))

        assertThat(errors.map { it.type to it.lineNo })
            .containsExactly(GradeErrorType.ROW_COUNT_MISMATCH to null, GradeErrorType.UNKNOWN_GRADE to 2)
        assertThat(listOf(errors.first().stopId, errors.first().arsNo, errors.first().stopName)).containsOnlyNulls()
        assertThat(errors.map { it.message }).containsExactly("밝힌 줄 수와 다름", "알 수 없는 등급")
    }

    @Test
    fun `한 줄의 값이 모두 비었거나 형식이 다르면 칸마다 오류를 준다`() {
        val empty = GradeLine(1, null, null, null, null)
        val malformed = GradeLine(2, "12", "123", "더미", "")

        val errors = GradeTableCheck.blockingErrors(2, listOf(empty, malformed))

        val types = listOf(GradeErrorType.INVALID_STOP_ID, GradeErrorType.INVALID_ARS_NO, GradeErrorType.UNKNOWN_GRADE)
        assertThat(errors.map { it.lineNo to it.type }).isEqualTo(types.map { 1 to it } + types.map { 2 to it })
    }

    @Test
    fun `같은 정류장 ID가 두 번 나오면 두 줄 모두 오류이고 형식이 다른 ID는 중복으로 세지 않는다`() {
        val lines = listOf(line(1), line(2, stopId = stopId(1)), line(3, stopId = "X"), line(4, stopId = "X"))

        val errors = GradeTableCheck.blockingErrors(4, lines)

        assertThat(errors.map { it.lineNo to it.type }).containsExactly(
            1 to GradeErrorType.DUPLICATED_STOP_ID,
            2 to GradeErrorType.DUPLICATED_STOP_ID,
            3 to GradeErrorType.INVALID_STOP_ID,
            4 to GradeErrorType.INVALID_STOP_ID,
        )
    }

    @Test
    fun `ID와 코드 형식이 모두 맞는 줄만 정류장과 견준다`() {
        val lines = listOf(line(1), line(2, stopId = "X"), line(3, arsNo = null), line(4, grade = "C"))

        assertThat(GradeTableCheck.comparableLines(lines).map { it.lineNo }).containsExactly(1, 4)
    }

    @Test
    fun `없는 것과 코드가 다른 것과 이름만 다른 것으로 나누고 코드와 이름이 모두 다르면 코드가 다른 것이다`() {
        val stops = listOf(
            stop(1),
            stop(3, arsNo = "99999", name = "다른 이름"),
            stop(4, name = "다른 이름"),
            stop(5, name = " 더미 정류장\n"),
            stop(6, arsNo = null),
        ).associateBy { it.stopId }

        val issues = GradeTableCheck.compare((1..6).map { line(it) }, stops)

        assertThat(issues.missing).containsExactly(GradeStopIssue(stopId(2), arsNo(2), NAME, null, null))
        assertThat(issues.codeMismatches).containsExactly(
            GradeStopIssue(stopId(3), arsNo(3), NAME, "99999", "다른 이름"),
            GradeStopIssue(stopId(6), arsNo(6), NAME, null, NAME),
        )
        assertThat(issues.nameDifferences).containsExactly(GradeStopIssue(stopId(4), arsNo(4), NAME, arsNo(4), "다른 이름"))
    }

    @Test
    fun `정류장 ID와 코드가 모두 맞아야 같은 정류장이다`() {
        assertThat(GradeTableCheck.isSameStop(line(1), stop(1, name = "다른 이름"))).isTrue()
        assertThat(GradeTableCheck.isSameStop(line(1), stop(1, arsNo = arsNo(2)))).isFalse()
        assertThat(GradeTableCheck.isSameStop(line(1), stop(2, arsNo = arsNo(1)))).isFalse()
    }

    private fun line(
        lineNo: Int,
        stopId: String? = stopId(lineNo),
        arsNo: String? = arsNo(lineNo),
        grade: String? = "A",
    ) = GradeLine(lineNo, stopId, arsNo, NAME, grade)

    private fun stop(
        number: Int,
        arsNo: String? = arsNo(number),
        name: String = NAME,
    ) = StopKey(UUID.randomUUID(), stopId(number), arsNo, name)

    private fun stopId(number: Int): String = "90000000$number"

    private fun arsNo(number: Int): String = "9000$number"

    private companion object {

        const val NAME = "더미 정류장"
    }
}
