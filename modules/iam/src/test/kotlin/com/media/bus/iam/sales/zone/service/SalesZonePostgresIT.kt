package com.media.bus.iam.sales.zone.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.test.PostgresTestDatabase
import com.media.bus.iam.sales.entity.SalesAgencyEntity
import com.media.bus.iam.sales.zone.entity.SalesZoneDistrictTable
import com.media.bus.iam.sales.zone.entity.SalesZoneTable
import com.media.bus.iam.sales.zone.entity.enums.ZoneType
import com.media.bus.iam.sales.zone.insertZone
import com.media.bus.iam.sales.zone.rejectionOf
import com.media.bus.iam.sales.zone.salesZoneService
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.DatabaseConfig
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.deleteAll
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import java.time.Duration
import java.time.LocalDate
import java.util.*
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** 판매 구역 changelog의 제약과 동시 등록을 실제 PostgreSQL로 확인한다(기본 비활성). 실패를 재시도로 가리지 않도록 트랜잭션을 한 번만 시도한다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named = "IAM_IT_JDBC_URL", matches = ".+")
@DisplayName("판매 구역 PostgreSQL 검증")
class SalesZonePostgresIT {

    private lateinit var db: Database
    private lateinit var database: PostgresTestDatabase
    private val adminId = UUID.randomUUID()
    private val start = LocalDate.of(2090, 3, 15)
    private val service = salesZoneService()

    @BeforeAll
    fun setUp() {
        database = PostgresTestDatabase.create("IAM", "iam_it_sales_zone", "db/changelog/iam/db.changelog-master.xml")
        db = Database.connect(
            url = database.url,
            driver = "org.postgresql.Driver",
            user = database.user,
            password = database.password,
            databaseConfig = DatabaseConfig { defaultMaxAttempts = 1 },
        )
    }

    @BeforeEach
    fun clearZones() {
        transaction(db) {
            SalesZoneDistrictTable.deleteAll()
            SalesZoneTable.deleteAll()
        }
    }

    @Test
    fun `파트너 구역에 회사가 없거나 다른 종류에 회사가 있는 행은 DB도 거절한다`() {
        val agencyId = saveAgency()

        assertThat(insertZoneSql("PARTNER", null)).isEqualTo(CHECK_VIOLATION)
        assertThat(insertZoneSql("STAFF", agencyId)).isEqualTo(CHECK_VIOLATION)
        assertThat(insertZoneSql("COMMON", agencyId)).isEqualTo(CHECK_VIOLATION)
        assertThat(insertZoneSql("PARTNER", agencyId)).isNull()
        assertThat(insertZoneSql("STAFF", null)).isNull()
        assertThat(insertZoneSql("COMMON", null)).isNull()
    }

    @Test
    fun `이름이 같은 구역은 DB도 거절한다`() {
        assertThat(insertZoneSql("STAFF", null, "같은 이름")).isNull()
        assertThat(insertZoneSql("COMMON", null, "같은 이름")).isEqualTo(UNIQUE_VIOLATION)
    }

    @Test
    fun `없는 구역의 지역 배정은 DB도 거절한다`() {
        val zoneId = transaction(db) { insertZone(ZoneType.STAFF) }

        assertThat(insertDistrictSql(UUID.randomUUID())).isEqualTo(FOREIGN_KEY_VIOLATION)
        assertThat(insertDistrictSql(zoneId)).isNull()
    }

    @ParameterizedTest(name = "{0}을 넣고 커밋하기 전에 다른 구역에 {1}")
    @CsvSource("41110,41110", "41,41110", "41110,41", "41111,41110")
    fun `먼저 넣은 요청이 커밋하기 전에 다른 구역에 겹치는 지역을 넣으면 뒤의 요청은 A0058이다`(first: String, second: String) {
        val (firstZone, secondZone) = transaction(db) { List(2) { insertZone(ZoneType.STAFF) } }

        val rejection = addWhileUncommitted(firstZone to first, secondZone to second)

        assertThat(rejection?.result?.code).isEqualTo("A0058")
        assertThat(storedDistricts()).containsExactly(firstZone to first)
    }

    @Test
    fun `서로 다른 구역에 겹치는 지역을 동시에 넣으면 하나만 되고 나머지는 모두 A0058이다`() {
        val zoneIds = transaction(db) { List(12) { insertZone(ZoneType.STAFF) } }
        val codes = listOf("41110", "41", "41111")
        val ready = CountDownLatch(zoneIds.size)

        val outcomes = Executors.newVirtualThreadPerTaskExecutor().use { pool ->
            zoneIds.mapIndexed { index, zoneId ->
                pool.submit(
                    Callable {
                        ready.countDown()
                        ready.await()
                        rejectionOf { add(zoneId, codes[index % codes.size]) }?.result?.code
                    },
                )
            }.map { it.get(30, TimeUnit.SECONDS) }
        }

        assertThat(outcomes.filter { it == null }).hasSize(1)
        assertThat(outcomes.filterNotNull()).hasSize(zoneIds.size - 1).containsOnly("A0058")
        val winner = outcomes.indexOf(null)
        assertThat(storedDistricts()).containsExactly(zoneIds[winner] to codes[winner % codes.size])
    }

    @Test
    fun `한 구역의 이름 바꾸기 여러 건과 여러 구역의 지역 넣기가 겹쳐도 교착 없이 모두 되고 이전 이름이 차례로 이어진다`() {
        val zoneIds = transaction(db) { List(4) { insertZone(ZoneType.STAFF, name = "처음 이름-$it") } }
        val renamedZone = zoneIds[1]
        val names = List(8) { "새 이름-$it" }
        val codes = listOf("11110", "11140", "41110", "41130")
        val ready = CountDownLatch(names.size + codes.size)

        val changes = Executors.newVirtualThreadPerTaskExecutor().use { pool ->
            val adds = zoneIds.zip(codes).map { (zoneId, code) ->
                pool.submit(
                    Callable {
                        ready.countDown()
                        ready.await()
                        add(zoneId, code)
                    },
                )
            }
            val renames = names.map { name ->
                pool.submit(
                    Callable {
                        ready.countDown()
                        ready.await()
                        transaction(db) { service.rename(renamedZone, name, adminId) }
                    },
                )
            }
            adds.forEach { it.get(30, TimeUnit.SECONDS) }
            renames.map { it.get(30, TimeUnit.SECONDS) }
        }

        val lastName = transaction(db) { service.findAll(start) }.single { it.id == renamedZone }.name
        assertThat(changes.map { it.after.name }).containsExactlyElementsOf(names)
        assertThat(changes.map { it.before?.name }).containsExactlyInAnyOrderElementsOf(listOf("처음 이름-1") + (names - lastName))
        assertThat(storedDistricts()).containsExactlyInAnyOrderElementsOf(zoneIds.zip(codes))
    }

    /** first를 넣고 커밋하지 않은 동안 second를 넣는다. second가 끝나거나 잠금을 기다리는 것을 본 뒤 first를 커밋하고, second의 거절을 돌려준다 */
    private fun addWhileUncommitted(first: Pair<UUID, String>, second: Pair<UUID, String>): BusinessException? {
        val added = CountDownLatch(1)
        val release = CountDownLatch(1)

        return Executors.newVirtualThreadPerTaskExecutor().use { pool ->
            val holder = pool.submit(
                Callable {
                    transaction(db) {
                        try {
                            service.addDistricts(first.first, listOf(first.second), start, adminId)
                        } finally {
                            added.countDown()
                        }

                        release.await(30, TimeUnit.SECONDS)
                    }
                },
            )

            try {
                assertThat(added.await(30, TimeUnit.SECONDS)).describedAs("먼저 넣기").isTrue()
                val follower = pool.submit(Callable { rejectionOf { add(second.first, second.second) } })
                awaitDoneOrBlocked(follower)
                release.countDown()
                assertThat(holder.get(30, TimeUnit.SECONDS)).describedAs("먼저 넣은 요청의 커밋").isTrue()
                follower.get(30, TimeUnit.SECONDS)
            } finally {
                release.countDown()
            }
        }
    }

    private fun awaitDoneOrBlocked(task: Future<*>) {
        val deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos()

        while (System.nanoTime() < deadline && !isDoneWithin(task, 50) && !hasLockWaiter()) {
            continue
        }
    }

    private fun isDoneWithin(task: Future<*>, millis: Long): Boolean =
        try {
            task.get(millis, TimeUnit.MILLISECONDS)
            true
        } catch (_: TimeoutException) {
            false
        }

    private fun connect(): Connection = DriverManager.getConnection(database.url, database.user, database.password)

    private fun hasLockWaiter(): Boolean = connect().use { connection ->
        connection.createStatement().use { statement ->
            statement.executeQuery(
                "SELECT 1 FROM pg_stat_activity WHERE wait_event_type = 'Lock' AND datname = current_database()",
            ).use { it.next() }
        }
    }

    private fun add(zoneId: UUID, regionCode: String) {
        transaction(db) { service.addDistricts(zoneId, listOf(regionCode), start, adminId) }
    }

    private fun storedDistricts(): List<Pair<UUID, String>> = transaction(db) {
        SalesZoneDistrictTable.selectAll().map { it[SalesZoneDistrictTable.zoneId] to it[SalesZoneDistrictTable.regionCode] }
    }

    private fun saveAgency(): UUID = transaction(db) { SalesAgencyEntity.create("테스트파트너-${UUID.randomUUID()}", adminId).id.value }

    private fun insertZoneSql(
        zoneType: String,
        agencyId: UUID?,
        name: String = "구역-${UUID.randomUUID()}",
    ): String? = sqlStateOf(
        "INSERT INTO auth.sales_zone (id, name, zone_type, agency_id, created_by, updated_by, created_at, updated_at) " +
            "VALUES (gen_random_uuid(), '$name', '$zoneType', ${agencyId?.let { "'$it'" } ?: "NULL"}, " +
            "gen_random_uuid(), gen_random_uuid(), now(), now())",
    )

    private fun insertDistrictSql(zoneId: UUID): String? = sqlStateOf(
        "INSERT INTO auth.sales_zone_district (id, zone_id, region_code, effective_from, effective_to, created_by, created_at) " +
            "VALUES (gen_random_uuid(), '$zoneId', '41110', DATE '$start', NULL, gen_random_uuid(), now())",
    )

    /** SQL을 실행하고, 거절되면 SQLSTATE를 성공하면 null을 돌려준다 */
    private fun sqlStateOf(sql: String): String? = connect().use { connection ->
        try {
            connection.createStatement().use { it.executeUpdate(sql) }
            null
        } catch (e: SQLException) {
            e.sqlState
        }
    }

    private companion object {

        const val CHECK_VIOLATION = "23514"
        const val UNIQUE_VIOLATION = "23505"
        const val FOREIGN_KEY_VIOLATION = "23503"
    }
}
