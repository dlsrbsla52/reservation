package com.media.bus.stop.grade

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.stop.entity.StopEntity
import com.media.bus.stop.entity.enums.StopSource
import com.media.bus.stop.entity.enums.StopType
import com.media.bus.stop.grade.GradeTestDatabase.Companion.arsNo
import com.media.bus.stop.grade.GradeTestDatabase.Companion.standardId
import com.media.bus.stop.grade.dto.RouteFileImportResult
import com.media.bus.stop.grade.dto.RouteFileStopRow
import com.media.bus.stop.grade.entity.enums.RouteFileRejectReason
import com.media.bus.stop.result.StopResult
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.util.*

/** 노선정류소 파일에서 DB에 없는 정류장만 넣고, 형식이 틀린 줄은 이유와 함께 돌려주는지 H2로 확인한다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("노선정류소 파일 넣기")
class RouteFileImportSpecTest {

    private val db = GradeTestDatabase()

    @BeforeEach
    fun clear() {
        db.clear()
    }

    @Test
    fun `DB에 없는 정류장만 넣고 이미 있는 정류장은 바꾸지 않는다`() {
        db.saveStop(standardId(1), arsNo(1), "원래 이름")

        val result = import(row(1, name = "파일의 이름"), row(2, name = "새 정류장"))

        assertThat(result.insertedCount to result.existingCount).isEqualTo(1 to 1)
        assertThat(result.rejected).isEmpty()
        assertThat(savedStops().mapValues { it.value.name })
            .containsExactlyInAnyOrderEntriesOf(mapOf(standardId(1) to "원래 이름", standardId(2) to "새 정류장"))
    }

    @Test
    fun `새로 넣은 정류장은 노선정류소 출처와 미분류 유형과 올린 사람과 좌표를 갖는다`() {
        import(row(1).copy(xCrd = "127.1234567", yCrd = "37.7654321"))

        val stop = savedStops().getValue(standardId(1))
        assertThat(stop.source to stop.type).isEqualTo(StopSource.ROUTE_FILE to StopType.UNCLASSIFIED)
        assertThat(stop.registeredBy).isEqualTo(db.adminId)
        assertThat(stop.x).isEqualTo("127.1234567")
        assertThat(stop.y).isEqualTo("37.7654321")
    }

    @Test
    fun `같은 줄을 두 번 올리면 두 번째는 0건을 넣고 정류장이 늘지 않는다`() {
        val rows = arrayOf(row(1), row(2), row(3))
        import(*rows)

        val second = import(*rows)

        assertThat(second.insertedCount to second.existingCount).isEqualTo(0 to 3)
        assertThat(savedStops()).hasSize(3)
    }

    @Test
    fun `한 번에 올린 줄에 같은 정류장이 두 번 나와도 하나만 넣는다`() {
        val result = import(row(1), row(1), row(2))

        assertThat(result.insertedCount).isEqualTo(2)
        assertThat(savedStops().keys).containsExactlyInAnyOrder(standardId(1), standardId(2))
    }

    @Test
    fun `정류장 코드 4자리는 앞에 0을 채워 저장하고 5자리는 그대로 두고 없으면 비운다`() {
        val result = import(row(1, arsNo = "9001"), row(2, arsNo = "90002"), row(3, arsNo = null))

        assertThat(result.insertedCount).isEqualTo(3)
        assertThat(savedStops().mapValues { it.value.arsNo })
            .containsExactlyInAnyOrderEntriesOf(mapOf(standardId(1) to "09001", standardId(2) to "90002", standardId(3) to null))
    }

    @Test
    fun `정류장 번호가 같아도 정류장 ID가 다르면 다른 정류장으로 넣는다`() {
        db.saveStop(standardId(1), arsNo(1))

        val result = import(row(2, arsNo = arsNo(1)))

        assertThat(result.insertedCount to result.existingCount).isEqualTo(1 to 0)
        assertThat(savedStops().values.map { it.arsNo }).containsExactly(arsNo(1), arsNo(1))
    }

    @Test
    fun `정류장 ID가 숫자 9자리가 아니면 INVALID_STOP_ID로 거절한다`() {
        val stopIds = listOf(null, "", "90000001", "9000000011", "90000000A")

        val result = import(*stopIds.map { row(1).copy(stopId = it) }.toTypedArray())

        assertThat(result.rejected.map { it.stopId to it.reason })
            .containsExactlyInAnyOrderElementsOf(stopIds.map { it to RouteFileRejectReason.INVALID_STOP_ID })
        assertThat(savedStops()).isEmpty()
    }

    @Test
    fun `정류장 코드에 숫자가 아닌 글자가 있거나 5자리를 넘으면 INVALID_ARS_NO로 거절한다`() {
        val result = import(row(1, arsNo = "9000A"), row(2, arsNo = "900011"))

        assertRejected(result, RouteFileRejectReason.INVALID_ARS_NO, 1, 2)
    }

    @Test
    fun `이름이 없거나 50자를 넘으면 INVALID_NAME으로 거절하고 50자는 넣는다`() {
        val longest = "가".repeat(50)

        val result = import(row(1, name = null), row(2, name = ""), row(3, name = longest + "가"), row(4, name = longest))

        assertRejected(result, RouteFileRejectReason.INVALID_NAME, 1, 2, 3)
        assertThat(savedStops().getValue(standardId(4)).name).isEqualTo(longest)
    }

    @Test
    fun `좌표가 없거나 숫자가 아니거나 위경도 범위를 벗어나면 INVALID_COORDINATE로 거절한다`() {
        val result = import(
            row(1).copy(xCrd = null),
            row(2).copy(yCrd = null),
            row(3).copy(xCrd = ""),
            row(4).copy(yCrd = "좌표"),
            row(5).copy(xCrd = "180.1"),
            row(6).copy(yCrd = "90.1"),
        )

        assertRejected(result, RouteFileRejectReason.INVALID_COORDINATE, 1, 2, 3, 4, 5, 6)
    }

    @Test
    fun `형식이 틀린 줄이 섞여 있어도 나머지 줄은 넣는다`() {
        val result = import(
            row(1).copy(stopId = "1"),
            row(2),
            row(3, arsNo = "ABCDE"),
            row(4, name = " "),
            row(5).copy(yCrd = "북쪽"),
            row(6),
        )

        assertThat(result.insertedCount).isEqualTo(2)
        assertThat(result.rejected.map { it.stopId to it.reason }).containsExactlyInAnyOrder(
            "1" to RouteFileRejectReason.INVALID_STOP_ID,
            standardId(3) to RouteFileRejectReason.INVALID_ARS_NO,
            standardId(4) to RouteFileRejectReason.INVALID_NAME,
            standardId(5) to RouteFileRejectReason.INVALID_COORDINATE,
        )
        assertThat(savedStops().keys).containsExactlyInAnyOrder(standardId(2), standardId(6))
    }

    @Test
    fun `줄이 없거나 1000줄을 넘으면 S0026이고 아무것도 넣지 않으며 1000줄은 받는다`() {
        listOf(0, 1_001).forEach { count ->
            assertThatThrownBy { import(*rows(count)) }
                .isInstanceOf(BusinessException::class.java)
                .extracting("result").isEqualTo(StopResult.INVALID_IMPORT_ROW_COUNT)
        }
        assertThat(savedStops()).isEmpty()

        assertThat(import(*rows(1_000)).insertedCount).isEqualTo(1_000)
    }

    private data class SavedStop(
        val name: String,
        val arsNo: String?,
        val x: String,
        val y: String,
        val type: StopType,
        val source: StopSource,
        val registeredBy: UUID?,
    )

    private fun savedStops(): Map<String, SavedStop> = db.tx {
        StopEntity.all().associate {
            it.stopId to SavedStop(
                name = it.stopName,
                arsNo = it.arsNo,
                x = it.xCrd.toPlainString(),
                y = it.yCrd.toPlainString(),
                type = it.stopsType,
                source = it.stopSource,
                registeredBy = it.registeredById,
            )
        }
    }

    private fun import(vararg rows: RouteFileStopRow): RouteFileImportResult = db.tx { db.importService.importStops(rows.toList(), db.adminId) }

    private fun rows(count: Int): Array<RouteFileStopRow> = (1..count).map { row(it) }.toTypedArray()

    private fun row(
        number: Int,
        arsNo: String? = arsNo(number),
        name: String? = "테스트 정류장 $number",
    ) = RouteFileStopRow(standardId(number), arsNo, name, "127.0", "37.5")

    private fun assertRejected(
        result: RouteFileImportResult,
        reason: RouteFileRejectReason,
        vararg numbers: Int,
    ) {
        assertThat(result.rejected.map { it.stopId to it.reason }).containsExactlyInAnyOrderElementsOf(numbers.map { standardId(it) to reason })
        assertThat(savedStops().keys).doesNotContainAnyElementsOf(numbers.map { standardId(it) })
    }
}
