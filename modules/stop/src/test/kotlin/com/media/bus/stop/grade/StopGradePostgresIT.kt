package com.media.bus.stop.grade

import com.media.bus.stop.dto.request.SimpleStopCreateRequest
import com.media.bus.stop.entity.StopEntity
import com.media.bus.stop.entity.StopTable
import com.media.bus.stop.entity.enums.StopType
import com.media.bus.stop.grade.dto.GradeTableRow
import com.media.bus.stop.grade.dto.RouteFileStopRow
import com.media.bus.stop.grade.entity.GradeTableTable
import com.media.bus.stop.grade.entity.ManagedStopTable
import com.media.bus.stop.grade.entity.StopGradeTable
import com.media.bus.stop.grade.entity.enums.GradeTableStatus
import com.media.bus.stop.grade.entity.enums.ManagedStopStatus
import com.media.bus.stop.grade.entity.enums.RegionSource
import com.media.bus.stop.grade.repository.GradeTableRepository
import com.media.bus.stop.grade.repository.ManagedStopRepository
import com.media.bus.stop.grade.service.ManagedStopQueryService
import com.media.bus.stop.grade.service.RouteFileImportService
import com.media.bus.stop.grade.service.StopGradeService
import com.media.bus.stop.region.repository.RegionRepository
import com.media.bus.stop.repository.StopRepository
import liquibase.Liquibase
import liquibase.database.DatabaseFactory
import liquibase.database.jvm.JdbcConnection
import liquibase.resource.ClassLoaderResourceAccessor
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.deleteAll
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** 관리 대상 정류장과 등급표 changelog의 제약과 동시 적용을 실제 PostgreSQL로 확인한다(기본 비활성). 테스트 DB(stop_grade_it)를 지우고 다시 만든다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named = "STOP_IT_JDBC_URL", matches = ".+")
@DisplayName("등급표 PostgreSQL 검증")
class StopGradePostgresIT {

    private val adminUrl: String = System.getenv("STOP_IT_JDBC_URL")
    private val user: String = System.getenv("STOP_IT_DB_USER") ?: "postgres"
    private val password: String = System.getenv("STOP_IT_DB_PASSWORD") ?: "it"
    private val adminId = UUID.randomUUID()

    private val importService = RouteFileImportService(StopRepository())
    private val gradeService = StopGradeService(GradeTableRepository(), ManagedStopRepository(), StopRepository())
    private val queryService = ManagedStopQueryService(ManagedStopRepository(), GradeTableRepository(), RegionRepository())
    private lateinit var db: Database

    @BeforeAll
    fun setUp() {
        connect(adminUrl).use {
            it.update("DROP DATABASE IF EXISTS stop_grade_it WITH (FORCE)")
            it.update("CREATE DATABASE stop_grade_it")
        }
        val url = adminUrl.substringBeforeLast('/') + "/stop_grade_it"
        connect(url).use { connection ->
            val database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(JdbcConnection(connection))
            Liquibase("db/changelog/stop/db.changelog-master.xml", ClassLoaderResourceAccessor(), database).update("")
        }
        db = Database.connect(url = url, driver = "org.postgresql.Driver", user = user, password = password)
    }

    @BeforeEach
    fun clear() {
        tx {
            StopGradeTable.deleteAll()
            ManagedStopTable.deleteAll()
            GradeTableTable.deleteAll()
            StopTable.deleteAll()
        }
    }

    @Test
    fun `changelog가 만든 세 테이블의 모든 칸에 가장 긴 값까지 쓰고 읽는다`() {
        val now = OffsetDateTime.parse("2026-12-22T09:00:00+09:00")
        val stop = saveStop(1)

        val tableId = tx {
            GradeTableTable.insertAndGetId {
                it[baseDate] = BASE_DATE
                it[status] = GradeTableStatus.RETIRED
                it[declaredCount] = 1
                it[memo] = "가".repeat(200)
                it[createdBy] = adminId
                it[activatedBy] = adminId
                it[activatedAt] = now
            }.value
        }
        val managedId = tx {
            ManagedStopTable.insertAndGetId {
                it[stopId] = stop
                it[status] = ManagedStopStatus.INACTIVE
                it[managedFrom] = BASE_DATE
                it[regionCode] = "41110"
                it[legalDongCode] = "4111012900"
                it[legalDongName] = "가".repeat(50)
                it[regionSource] = RegionSource.MANUAL
                it[regionResolvedAt] = now
                it[registeredById] = adminId
            }.value
        }
        tx {
            StopGradeTable.insertAndGetId {
                it[gradeTableId] = tableId
                it[lineNo] = 1
                it[standardStopId] = "9".repeat(50)
                it[arsNo] = "9".repeat(50)
                it[stopName] = "가".repeat(100)
                it[grade] = "가".repeat(20)
                it[managedStopId] = managedId
            }
        }

        val table = tx { GradeTableTable.selectAll().single() }
        val managed = tx { ManagedStopTable.selectAll().single() }
        val line = tx { StopGradeTable.selectAll().single() }
        assertThat(table[GradeTableTable.memo]).hasSize(200)
        assertThat(table[GradeTableTable.activatedAt]?.toInstant()).isEqualTo(now.toInstant())
        assertThat(managed[ManagedStopTable.legalDongName]).hasSize(50)
        assertThat(managed[ManagedStopTable.regionCode] to managed[ManagedStopTable.regionSource]).isEqualTo("41110" to RegionSource.MANUAL)
        assertThat(line[StopGradeTable.stopName]).hasSize(100)
        assertThat(line[StopGradeTable.managedStopId]).isEqualTo(managedId)
    }

    @Test
    fun `CURRENT 등급표가 둘이면 DB가 거절하고 다른 상태는 여럿이어도 된다`() {
        listOf(GradeTableStatus.DRAFT, GradeTableStatus.DRAFT, GradeTableStatus.RETIRED, GradeTableStatus.RETIRED, GradeTableStatus.CURRENT)
            .forEach { insertTable(it) }

        assertThat(sqlStateOf { insertTable(GradeTableStatus.CURRENT) }).isEqualTo(UNIQUE_VIOLATION)
        assertThat(statuses().values.count { it == GradeTableStatus.CURRENT }).isEqualTo(1)
    }

    @Test
    fun `한 등급표에 같은 줄 번호가 둘이면 DB가 거절하고 다른 등급표면 받는다`() {
        val first = insertTable(GradeTableStatus.DRAFT)
        val second = insertTable(GradeTableStatus.DRAFT)
        insertLine(first, 1)
        insertLine(second, 1)

        assertThat(sqlStateOf { insertLine(first, 1) }).isEqualTo(UNIQUE_VIOLATION)
    }

    @Test
    fun `같은 정류장을 두 번 등록하거나 없는 정류장을 등록하면 DB가 거절한다`() {
        val stop = saveStop(1)
        insertManaged(stop)

        assertThat(sqlStateOf { insertManaged(stop) }).isEqualTo(UNIQUE_VIOLATION)
        assertThat(sqlStateOf { insertManaged(UUID.randomUUID()) }).isEqualTo(FOREIGN_KEY_VIOLATION)
    }

    @Test
    fun `노선정류소 넣기부터 등급표 올리기와 두 번 적용과 삭제까지 PostgreSQL에서 돈다`() {
        val imported = tx { importService.importStops(listOf(fileRow(1), fileRow(2)), adminId) }
        val table = tx { gradeService.create(BASE_DATE, 3, null, adminId).id }
        tx { gradeService.appendRows(table, listOf(gradeRow(1, "A"), gradeRow(2, "A"))) }
        val appended = tx { gradeService.appendRows(table, listOf(gradeRow(2, "SSA"), gradeRow(3, "B"))) }

        val first = tx { gradeService.activate(table, adminId) }
        tx { importService.importStops(listOf(fileRow(2), fileRow(3)), adminId) }
        val second = tx { gradeService.activate(table, adminId) }
        val draft = tx { gradeService.create(BASE_DATE, 1, null, adminId).id }
        tx { gradeService.appendRows(draft, listOf(gradeRow(1, "A"))) }
        tx { gradeService.delete(draft) }

        assertThat(imported.insertedCount).isEqualTo(2)
        assertThat(appended.rowCount).isEqualTo(3)
        assertThat(first.registeredCount to first.unregisteredCount).isEqualTo(2 to 1)
        assertThat(second.registeredCount to second.unregisteredCount).isEqualTo(1 to 0)
        assertThat(statuses()).containsExactlyInAnyOrderEntriesOf(mapOf(table to GradeTableStatus.CURRENT))
        val bookable = tx { queryService.findBookablePage(null, 0, 20) }.items
        val infos = tx { queryService.findInfoByIds(bookable.map { it.stopId }) }
        assertThat(bookable.associate { it.standardStopId to infos.getValue(it.stopId).grade?.name })
            .containsExactlyInAnyOrderEntriesOf(mapOf(standardId(1) to "A", standardId(2) to "SSA", standardId(3) to "B"))
    }

    @Test
    fun `적용된 등급표가 없을 때 두 등급표를 동시에 적용해도 CURRENT가 하나다`() {
        assertOneCurrentAfterOverlap(draft(1), draft(2))
    }

    @Test
    fun `적용된 등급표가 있을 때 두 등급표를 동시에 적용해도 CURRENT가 하나다`() {
        val previous = draft(9)
        tx { gradeService.activate(previous, adminId) }

        assertOneCurrentAfterOverlap(draft(1), draft(2))

        assertThat(statuses().getValue(previous)).isEqualTo(GradeTableStatus.RETIRED)
    }

    /** 첫 적용이 커밋하기 전에 두 번째 적용을 시작시킨다. 두 번째는 막혀 기다리거나, 바로 끝나거나, 실패할 수 있다 */
    private fun assertOneCurrentAfterOverlap(first: UUID, second: UUID) {
        val firstActivated = CountDownLatch(1)
        val secondFinished = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)

        val succeeded = try {
            val firstResult = pool.submit(
                Callable {
                    runCatching {
                        tx {
                            maxAttempts = 1
                            gradeService.activate(first, adminId)
                            firstActivated.countDown()
                            secondFinished.await(OVERLAP_SECONDS, TimeUnit.SECONDS)
                        }
                    }.also { firstActivated.countDown() }
                },
            )
            val secondResult = pool.submit(
                Callable {
                    firstActivated.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    runCatching {
                        tx {
                            maxAttempts = 1
                            gradeService.activate(second, adminId)
                        }
                    }.also { secondFinished.countDown() }
                },
            )
            mapOf(first to firstResult, second to secondResult).mapValues { it.value.get(TIMEOUT_SECONDS, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }

        assertThat(succeeded.getValue(first).exceptionOrNull()).isNull()
        val statuses = statuses()
        assertThat(statuses.values.count { it == GradeTableStatus.CURRENT }).isEqualTo(1)
        succeeded.forEach { (table, result) ->
            val expected = if (result.isSuccess) listOf(GradeTableStatus.CURRENT, GradeTableStatus.RETIRED) else listOf(GradeTableStatus.DRAFT)
            assertThat(statuses.getValue(table)).isIn(expected)
        }
    }

    private fun draft(number: Int): UUID {
        saveStop(number)
        val table = tx { gradeService.create(BASE_DATE, 1, null, adminId).id }
        tx { gradeService.appendRows(table, listOf(gradeRow(number, "A"))) }

        return table
    }

    private fun saveStop(number: Int): UUID = tx {
        val request = SimpleStopCreateRequest(standardId(number), "테스트 정류장 $number", "127.0", "37.5", arsNo(number), StopType.UNCLASSIFIED)
        StopEntity.createFromRequest(request, adminId).id.value
    }

    private fun insertTable(tableStatus: GradeTableStatus): UUID = tx {
        GradeTableTable.insertAndGetId {
            it[baseDate] = BASE_DATE
            it[status] = tableStatus
            it[declaredCount] = 1
            it[createdBy] = adminId
        }.value
    }

    private fun insertLine(tableId: UUID, number: Int): EntityID<UUID> = tx {
        StopGradeTable.insertAndGetId {
            it[gradeTableId] = tableId
            it[lineNo] = number
        }
    }

    private fun insertManaged(stopPk: UUID): EntityID<UUID> = tx {
        ManagedStopTable.insertAndGetId {
            it[stopId] = stopPk
            it[status] = ManagedStopStatus.ACTIVE
            it[managedFrom] = BASE_DATE
            it[registeredById] = adminId
        }
    }

    private fun statuses(): Map<UUID, GradeTableStatus> = tx {
        GradeTableTable.selectAll().associate { it[GradeTableTable.id].value to it[GradeTableTable.status] }
    }

    private fun sqlStateOf(block: () -> Unit): String? {
        val error = assertThrows<SQLException> { block() }

        return generateSequence<Throwable>(error) { it.cause }.filterIsInstance<SQLException>().firstNotNullOfOrNull { it.sqlState }
    }

    private fun gradeRow(number: Int, grade: String) = GradeTableRow(number, standardId(number), arsNo(number), "테스트 정류장 $number", grade)

    private fun fileRow(number: Int) = RouteFileStopRow(standardId(number), arsNo(number), "테스트 정류장 $number", "127.0", "37.5")

    private fun standardId(number: Int): String = "%09d".format(900_000_000 + number)

    private fun arsNo(number: Int): String = "%05d".format(90_000 + number)

    private fun <T> tx(block: JdbcTransaction.() -> T): T = transaction(db) { block() }

    private fun connect(url: String): Connection = DriverManager.getConnection(url, user, password)

    private fun Connection.update(sql: String) {
        createStatement().use { it.execute(sql) }
    }

    private companion object {

        const val UNIQUE_VIOLATION = "23505"
        const val FOREIGN_KEY_VIOLATION = "23503"
        const val OVERLAP_SECONDS = 2L
        const val TIMEOUT_SECONDS = 30L
        val BASE_DATE: LocalDate = LocalDate.of(2026, 12, 1)
    }
}
