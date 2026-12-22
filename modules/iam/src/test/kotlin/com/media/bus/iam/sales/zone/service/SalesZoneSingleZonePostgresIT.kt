package com.media.bus.iam.sales.zone.service

import com.media.bus.iam.sales.zone.entity.SalesZoneDistrictTable
import com.media.bus.iam.sales.zone.entity.SalesZoneTable
import com.media.bus.iam.sales.zone.entity.enums.ZoneType
import com.media.bus.iam.sales.zone.insertZone
import com.media.bus.iam.sales.zone.rejectionOf
import com.media.bus.iam.sales.zone.salesZoneService
import liquibase.Liquibase
import liquibase.database.DatabaseFactory
import liquibase.database.jvm.JdbcConnection
import liquibase.resource.ClassLoaderResourceAccessor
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
import java.sql.DriverManager
import java.time.LocalDate
import java.util.*
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** 구역이 하나뿐일 때도 동시에 넣은 겹치는 지역이 하나만 들어가는지 실제 PostgreSQL로 확인한다(기본 비활성) */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named = "IAM_IT_JDBC_URL", matches = ".+")
@DisplayName("판매 구역 하나뿐일 때 PostgreSQL 동시 등록")
class SalesZoneSingleZonePostgresIT {

    private lateinit var db: Database
    private val adminId = UUID.randomUUID()
    private val start = LocalDate.of(2090, 3, 15)
    private val service = salesZoneService()

    @BeforeAll
    fun setUp() {
        val url = System.getenv("IAM_IT_JDBC_URL")
        val user = System.getenv("IAM_IT_DB_USER") ?: "postgres"
        val password = System.getenv("IAM_IT_DB_PASSWORD") ?: "it"
        DriverManager.getConnection(url, user, password).use { connection ->
            val database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(JdbcConnection(connection))
            Liquibase("db/changelog/iam/db.changelog-master.xml", ClassLoaderResourceAccessor(), database).update("")
        }
        db = Database.connect(url, "org.postgresql.Driver", user, password, databaseConfig = DatabaseConfig { defaultMaxAttempts = 1 })
    }

    @BeforeEach
    fun clearZones() {
        transaction(db) {
            SalesZoneDistrictTable.deleteAll()
            SalesZoneTable.deleteAll()
        }
    }

    @Test
    fun `하나뿐인 구역에 겹치는 지역을 동시에 넣으면 하나만 되고 나머지는 모두 A0058이다`() {
        val zoneId = transaction(db) { insertZone(ZoneType.STAFF) }
        val codes = listOf("41110", "41", "41111")
        val ready = CountDownLatch(codes.size * 3)

        val outcomes = Executors.newVirtualThreadPerTaskExecutor().use { pool ->
            List(codes.size * 3) { index ->
                pool.submit(
                    Callable {
                        ready.countDown()
                        ready.await()
                        rejectionOf { transaction(db) { service.addDistricts(zoneId, listOf(codes[index % codes.size]), start, adminId) } }
                            ?.result?.code
                    },
                )
            }.map { it.get(30, TimeUnit.SECONDS) }
        }

        assertThat(outcomes.filter { it == null }).hasSize(1)
        assertThat(outcomes.filterNotNull()).hasSize(codes.size * 3 - 1).containsOnly("A0058")
        assertThat(transaction(db) { SalesZoneDistrictTable.selectAll().count() }).isEqualTo(1)
    }
}
