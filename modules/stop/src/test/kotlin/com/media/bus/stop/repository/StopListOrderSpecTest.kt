package com.media.bus.stop.repository

import com.media.bus.stop.entity.StopTable
import com.media.bus.stop.entity.enums.ChangeSource
import com.media.bus.stop.entity.enums.StopSource
import com.media.bus.stop.entity.enums.StopType
import com.media.bus.stop.map.dto.StopBoundsCriteria
import com.media.bus.stop.map.repository.StopMapRepository
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.deleteAll
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.math.BigDecimal
import java.util.*

/** 이름이나 좌표가 같은 정류소도 순서가 정해져 있는지 H2로 확인한다. 이름과 번호는 지어낸 값이다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("정류소 목록과 지도 마커의 순서")
class StopListOrderSpecTest {

    private val database = Database.connect(
        "jdbc:h2:mem:stop_order_${UUID.randomUUID().toString().take(8)};MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        driver = "org.h2.Driver",
    )

    init {
        tx {
            exec("CREATE SCHEMA IF NOT EXISTS stop")
            SchemaUtils.create(StopTable)
        }
    }

    @BeforeEach
    fun clear() {
        tx { StopTable.deleteAll() }
    }

    @Test
    fun `이름이 같은 정류소는 표준 ID 순이고 작은 페이지로 끝까지 넘기면 모두 정확히 한 번씩 나온다`() {
        val sameNameIds = listOf(7, 2, 9, 4, 1, 8, 3, 6, 5).map { 900_000_000 + it }
        tx {
            saveStop(900_000_000, "나 정류장")
            sameNameIds.forEach { saveStop(it, "가 정류장") }
            saveStop(900_000_010, "가 가장 앞")
        }

        val pages = tx {
            (0..MAX_PAGES).map { page -> StopRepository().findListPaged(null, null, page, PAGE_SIZE).map { it.stopName to it.stopId } }
                .takeWhile { it.isNotEmpty() }
        }

        assertThat(pages.map { it.size }).containsExactly(PAGE_SIZE, PAGE_SIZE, PAGE_SIZE, 2)
        assertThat(pages.flatten()).containsExactlyElementsOf(
            listOf("가 가장 앞" to "900000010") + sameNameIds.sorted().map { "가 정류장" to it.toString() } + ("나 정류장" to "900000000"),
        )
    }

    @Test
    fun `좌표가 같은 정류소의 마커는 PK 순이다`() {
        val pks = listOf(
            "80000000-0000-7000-8000-000000000001",
            "00000000-0000-7000-8000-000000000003",
            "ffffffff-0000-7000-8000-000000000002",
            "00000000-0000-7000-8000-000000000001",
            "7fffffff-0000-7000-8000-000000000005",
            "00000000-0000-7000-8000-000000000002",
        ).map(UUID::fromString)
        tx { pks.forEachIndexed { index, pk -> saveStop(900_000_000 + index, "더미 정류장", pk) } }

        val (markers, ordered) = tx {
            val found = StopMapRepository().findMarkersInBounds(StopBoundsCriteria.of("37.0", "126.0", "38.0", "128.0", null))

            found.map { it.id } to idsOrderedByDatabase()
        }

        assertThat(ordered).hasSameSizeAs(pks).isNotEqualTo(pks)
        assertThat(markers).containsExactlyElementsOf(ordered)
    }

    private fun JdbcTransaction.idsOrderedByDatabase(): List<UUID> =
        exec("SELECT id FROM stop.stop ORDER BY id") { rs ->
            val ids = mutableListOf<UUID>()
            while (rs.next()) ids += rs.getObject(1, UUID::class.java)
            ids.toList()
        }.orEmpty()

    private fun saveStop(
        number: Int,
        name: String,
        pk: UUID = UUID.randomUUID(),
    ) {
        StopTable.insert {
            it[id] = pk
            it[stopId] = number.toString()
            it[stopName] = name
            it[xCrd] = BigDecimal("127.0")
            it[yCrd] = BigDecimal("37.5")
            it[stopsType] = StopType.CENTER_LANE
            it[registeredBySource] = ChangeSource.USER
            it[stopSource] = StopSource.MANUAL
        }
    }

    private fun <T> tx(block: JdbcTransaction.() -> T): T = transaction(database) { block() }

    private companion object {

        const val PAGE_SIZE = 3
        const val MAX_PAGES = 10
    }
}
