package com.media.bus.stop.service

import com.media.bus.stop.dto.external.SeoulBusStopRow
import com.media.bus.stop.entity.StopTable
import com.media.bus.stop.entity.StopUpdateHistoryTable
import com.media.bus.stop.entity.enums.StopType
import com.media.bus.stop.repository.StopRepository
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.deleteAll
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.util.UUID

/** 공공 API 한 페이지를 H2에 실제로 저장하고 다시 읽어, 행마다 저장·갱신·거부가 갈리는지 확인한다 */
@DisplayName("공공 API 정류소 한 페이지 저장")
class StopBulkPersistSpecTest {

    private val service = StopBulkPersistService(StopRepository())

    @BeforeEach
    fun clear() {
        transaction(database) {
            StopUpdateHistoryTable.deleteAll()
            StopTable.deleteAll()
        }
    }

    @Test
    fun `없는 정류소는 저장한다`() {
        val result = persist(row(1, name = "가나 정류장", xCrd = "127.01", yCrd = "37.51", nodeId = "90001", type = "마을버스"))

        assertThat(result).isEqualTo(Counts(saved = 1))
        assertThat(stops()).containsExactly(SavedStop(stopNo(1), "가나 정류장", "127.01", "37.51", "90001", StopType.VILLAGE_BUS))
        assertThat(histories()).isEmpty()
    }

    @Test
    fun `저장된 값과 다르면 갱신하고 변경 이력을 한 줄 남긴다`() {
        persist(row(1, name = "가나 정류장", xCrd = "127.01", yCrd = "37.51", nodeId = "90001", type = "마을버스"))

        val result = persist(row(1, name = "다라 정류장", xCrd = "127.02", yCrd = "37.52", nodeId = "90002", type = "중앙차로"))

        val before = SavedStop(stopNo(1), "가나 정류장", "127.01", "37.51", "90001", StopType.VILLAGE_BUS)
        val after = SavedStop(stopNo(1), "다라 정류장", "127.02", "37.52", "90002", StopType.CENTER_LANE)
        assertThat(result).isEqualTo(Counts(updated = 1))
        assertThat(stops()).containsExactly(after)
        assertThat(histories()).containsExactly(SavedHistory(before, after))
    }

    @Test
    fun `값이 하나만 달라도 갱신한다`() {
        persist(row(1), row(2), row(3), row(4), row(5))

        val result = persist(
            row(1, name = "바뀐 정류장"),
            row(2, xCrd = "127.09"),
            row(3, yCrd = "37.59"),
            row(4, nodeId = "90009"),
            row(5, type = "일반차로"),
        )

        assertThat(result).isEqualTo(Counts(updated = 5))
        assertThat(stops()).containsExactly(
            savedStop(1).copy(name = "바뀐 정류장"),
            savedStop(2).copy(xCrd = "127.09"),
            savedStop(3).copy(yCrd = "37.59"),
            savedStop(4).copy(arsNo = "90009"),
            savedStop(5).copy(type = StopType.GENERAL_LANE),
        )
        assertThat(histories()).hasSize(5)
    }

    @Test
    fun `저장된 값과 같으면 그대로 두고 이력을 남기지 않는다`() {
        persist(row(1))

        val result = persist(row(1))

        assertThat(result).isEqualTo(Counts(skipped = 1))
        assertThat(stops()).containsExactly(savedStop(1))
        assertThat(histories()).isEmpty()
    }

    @Test
    fun `정류소 ID가 9자리 숫자가 아니면 그 행만 거부한다`() {
        val result = persist(row(1), row(2).copy(stopsNo = "90001"), row(3).copy(stopsNo = "90000000A"), row(4))

        assertThat(result).isEqualTo(Counts(saved = 2, failed = 2))
        assertThat(stops()).containsExactly(savedStop(1), savedStop(4))
    }

    @Test
    fun `좌표가 불량이면 그 행만 거부한다`() {
        val result = persist(row(1), row(2, xCrd = "좌표없음"), row(3, yCrd = ""), row(4, xCrd = "181"), row(5, yCrd = "91"), row(6))

        assertThat(result).isEqualTo(Counts(saved = 2, failed = 4))
        assertThat(stops()).containsExactly(savedStop(1), savedStop(6))
    }

    @Test
    fun `모르는 유형이면 그 행만 거부하고 나머지는 저장한다`() {
        val result = persist(row(1), row(2, type = UNKNOWN_TYPE), row(3))

        assertThat(result).isEqualTo(Counts(saved = 2, failed = 1))
        assertThat(stops()).containsExactly(savedStop(1), savedStop(3))
    }

    @Test
    fun `이미 저장된 정류소의 행이 모르는 유형이면 저장된 값과 이력을 그대로 둔다`() {
        persist(row(1))

        val result = persist(
            row(1, name = "바뀐 정류장", xCrd = "127.09", yCrd = "37.59", nodeId = "90009", type = UNKNOWN_TYPE),
            row(2),
        )

        assertThat(result).isEqualTo(Counts(saved = 1, failed = 1))
        assertThat(stops()).containsExactly(savedStop(1), savedStop(2))
        assertThat(histories()).isEmpty()
    }

    @Test
    fun `유형 앞뒤의 공백은 무시한다`() {
        persist(row(1, type = "마을버스"))

        val result = persist(row(1, type = " 마을버스 "), row(2, type = "  중앙차로"), row(3, type = "일반차로 "))

        assertThat(result).isEqualTo(Counts(saved = 2, skipped = 1))
        assertThat(stops().map { it.type }).containsExactly(StopType.VILLAGE_BUS, StopType.CENTER_LANE, StopType.GENERAL_LANE)
    }

    @Test
    fun `이름이 50자면 저장하고 50자를 넘으면 그 행만 거부한다`() {
        val longestName = "가".repeat(50)

        val result = persist(row(1, name = longestName), row(2, name = "나".repeat(51)), row(3))

        assertThat(result).isEqualTo(Counts(saved = 2, failed = 1))
        assertThat(stops()).containsExactly(savedStop(1).copy(name = longestName), savedStop(3))
    }

    @Test
    fun `이미 저장된 정류소의 행도 이름이 50자를 넘으면 거부하고 그대로 둔다`() {
        persist(row(1))

        val result = persist(row(1, name = "나".repeat(51)), row(2))

        assertThat(result).isEqualTo(Counts(saved = 1, failed = 1))
        assertThat(stops()).containsExactly(savedStop(1), savedStop(2))
        assertThat(histories()).isEmpty()
    }

    @Test
    fun `DB에 없는 정류소가 한 페이지에 두 번 오면 첫 행만 저장하고 나머지는 거부로 센다`() {
        val result = persist(row(1, name = "첫 행"), row(2), row(1, name = "둘째 행"))

        assertThat(result).isEqualTo(Counts(saved = 2, failed = 1))
        assertThat(stops()).containsExactly(savedStop(1).copy(name = "첫 행"), savedStop(2))
        assertThat(histories()).isEmpty()
    }

    @Test
    fun `DB에 있는 정류소가 한 페이지에 두 번 오면 첫 행만 반영하고 나머지는 거부로 센다`() {
        persist(row(1))

        val result = persist(row(1, name = "첫 행"), row(1, name = "둘째 행"))

        assertThat(result).isEqualTo(Counts(updated = 1, failed = 1))
        assertThat(stops()).containsExactly(savedStop(1).copy(name = "첫 행"))
        assertThat(histories()).hasSize(1)
    }

    @Test
    fun `같은 정류소의 첫 행이 거부되면 뒤의 정상 행을 저장한다`() {
        val result = persist(row(1, name = "첫 행", xCrd = "좌표없음"), row(1, name = "둘째 행"))

        assertThat(result).isEqualTo(Counts(saved = 1, failed = 1))
        assertThat(stops()).containsExactly(savedStop(1).copy(name = "둘째 행"))
    }

    @Test
    fun `정류장 번호가 5자리가 아니면 비우고 저장한다`() {
        val result = persist(row(1, nodeId = ""), row(2, nodeId = "9001"), row(3, nodeId = "900010001"))

        assertThat(result).isEqualTo(Counts(saved = 3))
        assertThat(stops()).containsExactly(savedStop(1).copy(arsNo = null), savedStop(2).copy(arsNo = null), savedStop(3).copy(arsNo = null))
    }

    @Test
    fun `저장과 갱신과 거부가 섞여도 네 건수의 합은 받은 행 수와 같다`() {
        persist(row(1), row(2))
        val rows = listOf(
            row(1),
            row(2, name = "바뀐 정류장"),
            row(3),
            row(3),
            row(4, type = UNKNOWN_TYPE),
            row(5, name = "나".repeat(51)),
            row(6, xCrd = "좌표없음"),
            row(7).copy(stopsNo = "90001"),
            row(8, nodeId = ""),
        )

        val result = persist(*rows.toTypedArray())

        assertThat(result).isEqualTo(Counts(saved = 2, updated = 1, skipped = 1, failed = 5))
        assertThat(result.saved + result.updated + result.skipped + result.failed).isEqualTo(rows.size)
    }

    /** 한 페이지를 트랜잭션 하나로 저장하고 건수를 돌려준다 */
    private fun persist(vararg rows: SeoulBusStopRow): Counts {
        val result = transaction(database) { service.persistPage(rows.toList()) }

        return Counts(result.saved, result.updated, result.skipped, result.failed)
    }

    private fun stops(): List<SavedStop> = transaction(database) {
        StopTable.selectAll().map {
            SavedStop(
                stopNo = it[StopTable.stopId],
                name = it[StopTable.stopName],
                xCrd = it[StopTable.xCrd].plain(),
                yCrd = it[StopTable.yCrd].plain(),
                arsNo = it[StopTable.arsNo],
                type = it[StopTable.stopsType],
            )
        }.sortedBy { it.stopNo }
    }

    private fun histories(): List<SavedHistory> = transaction(database) {
        val stopNos = StopTable.selectAll().associate { it[StopTable.id] to it[StopTable.stopId] }

        StopUpdateHistoryTable.selectAll().map {
            val stopNo = stopNos.getValue(it[StopUpdateHistoryTable.stopId])

            SavedHistory(
                before = SavedStop(
                    stopNo = stopNo,
                    name = it[StopUpdateHistoryTable.oldStopName],
                    xCrd = it[StopUpdateHistoryTable.oldXCrd]?.plain(),
                    yCrd = it[StopUpdateHistoryTable.oldYCrd]?.plain(),
                    arsNo = it[StopUpdateHistoryTable.oldArsNo],
                    type = it[StopUpdateHistoryTable.oldStopsType],
                ),
                after = SavedStop(
                    stopNo = stopNo,
                    name = it[StopUpdateHistoryTable.newStopName],
                    xCrd = it[StopUpdateHistoryTable.newXCrd]?.plain(),
                    yCrd = it[StopUpdateHistoryTable.newYCrd]?.plain(),
                    arsNo = it[StopUpdateHistoryTable.newArsNo],
                    type = it[StopUpdateHistoryTable.newStopsType],
                ),
            )
        }
    }

    private fun BigDecimal.plain(): String = stripTrailingZeros().toPlainString()

    private fun row(
        number: Int,
        name: String = "테스트 정류장",
        xCrd: String = "127.01",
        yCrd: String = "37.51",
        nodeId: String = "90001",
        type: String = "중앙차로",
    ) = SeoulBusStopRow(stopNo(number), name, xCrd, yCrd, nodeId, type)

    /** 값을 따로 주지 않은 [row]가 저장된 모습 */
    private fun savedStop(number: Int) = SavedStop(stopNo(number), "테스트 정류장", "127.01", "37.51", "90001", StopType.CENTER_LANE)

    private fun stopNo(number: Int): String = "%09d".format(900_000_000 + number)

    /** 한 페이지의 처리 건수 */
    private data class Counts(
        val saved: Int = 0,
        val updated: Int = 0,
        val skipped: Int = 0,
        val failed: Int = 0,
    )

    /** DB에서 다시 읽은 정류소 값 */
    private data class SavedStop(
        val stopNo: String,
        val name: String?,
        val xCrd: String?,
        val yCrd: String?,
        val arsNo: String?,
        val type: StopType?,
    )

    /** DB에서 다시 읽은 변경 이력의 이전 값과 새 값 */
    private data class SavedHistory(
        val before: SavedStop,
        val after: SavedStop,
    )

    private companion object {

        const val UNKNOWN_TYPE = "지어낸유형"

        val database: Database by lazy {
            Database.connect(
                "jdbc:h2:mem:bulk_persist_${UUID.randomUUID().toString().take(8)};MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
                driver = "org.h2.Driver",
            ).also {
                transaction(it) {
                    exec("CREATE SCHEMA IF NOT EXISTS stop")
                    SchemaUtils.create(StopTable, StopUpdateHistoryTable)
                }
            }
        }
    }
}
