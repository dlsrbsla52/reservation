package com.media.bus.stop.region

import com.media.bus.stop.region.repository.RegionRepository
import com.media.bus.stop.region.service.RegionService
import liquibase.Liquibase
import liquibase.database.DatabaseFactory
import liquibase.database.jvm.JdbcConnection
import liquibase.resource.ClassLoaderResourceAccessor
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException

/** V008 지역 테이블의 시드·CHECK·FK와 조회를 실제 PostgreSQL로 확인한다(기본 비활성). 테스트 DB(stop_region_it)를 지우고 다시 만든다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named = "STOP_IT_JDBC_URL", matches = ".+")
@DisplayName("지역 기준 데이터 PostgreSQL 검증")
class RegionSeedPostgresIT {

    private val adminUrl: String = System.getenv("STOP_IT_JDBC_URL")
    private val user: String = System.getenv("STOP_IT_DB_USER") ?: "postgres"
    private val password: String = System.getenv("STOP_IT_DB_PASSWORD") ?: "it"
    private lateinit var url: String

    @BeforeAll
    fun setUp() {
        connect(adminUrl).use {
            it.update("DROP DATABASE IF EXISTS stop_region_it WITH (FORCE)")
            it.update("CREATE DATABASE stop_region_it")
        }
        url = adminUrl.substringBeforeLast('/') + "/stop_region_it"
        connect(url).use { connection ->
            val database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(JdbcConnection(connection))
            Liquibase("db/changelog/stop/db.changelog-master.xml", ClassLoaderResourceAccessor(), database).update("")
        }
    }

    @Test
    fun `V008 시드는 시도 16개와 서울 25개를 포함한 시군구 230개이고 시도는 상위 코드가 비어 있다`() {
        connect(url).use {
            assertThat(it.count("SELECT COUNT(*) FROM stop.region WHERE level = 'SIDO' AND parent_code IS NULL")).isEqualTo(16)
            assertThat(it.count("SELECT COUNT(*) FROM stop.region WHERE level = 'SIGUNGU'")).isEqualTo(230)
            assertThat(it.count("SELECT COUNT(*) FROM stop.region WHERE level = 'SIGUNGU' AND parent_code = '11'")).isEqualTo(25)
            assertThat(it.count("SELECT COUNT(*) FROM stop.region WHERE NOT active")).isZero()
            assertThat(it.count("SELECT COUNT(*) FROM stop.region")).isEqualTo(RegionSeedCsv.rows().size.toLong())
        }
    }

    @Test
    fun `코드 형식과 단계와 상위 코드가 맞지 않으면 CHECK가 거절한다`() {
        listOf(
            "('1', '가', 'SIDO', NULL)",
            "('111', '가', 'SIDO', NULL)",
            "('99', '가', 'SIDO', '11')",
            "('11999', '가', 'SIGUNGU', NULL)",
            "('11999', '가', 'SIGUNGU', '41')",
            "('11', '가', 'SIGUNGU', '11')",
            "('11999', '가', 'DONG', '11')",
        ).forEach { values ->
            assertThatThrownBy { connect(url).use { it.update("INSERT INTO stop.region (code, name, level, parent_code) VALUES $values") } }
                .isInstanceOf(SQLException::class.java).hasMessageContaining("ck_region_code_level")
        }
    }

    @Test
    fun `없는 시도를 상위로 두면 FK가 거절하고 같은 시도 안의 같은 이름은 유니크 제약이 거절한다`() {
        assertThatThrownBy {
            connect(url).use { it.update("INSERT INTO stop.region (code, name, level, parent_code) VALUES ('98001', '가', 'SIGUNGU', '98')") }
        }
            .isInstanceOf(SQLException::class.java).hasMessageContaining("fk_region_parent")
        assertThatThrownBy {
            connect(url).use { it.update("INSERT INTO stop.region (code, name, level, parent_code) VALUES ('11999', '종로구', 'SIGUNGU', '11')") }
        }
            .isInstanceOf(SQLException::class.java).hasMessageContaining("uq_region_parent_name")
    }

    @Test
    fun `할증 자치구 검증이 쓰는 코드 묶음 조회와 이름 변환이 시드에서 동작한다`() {
        val db = Database.connect(url = url, driver = "org.postgresql.Driver", user = user, password = password)
        val service = RegionService(RegionRepository())

        val found = transaction(db) { service.findByCodes(listOf("11", "11110", "41", "41110", "99999")) }.associate { it.code to it.parentCode }
        val resolved = transaction(db) { listOf(service.resolve("서울특별시", "종로구"), service.resolve("경기도", null)) }.map { it?.code }

        assertThat(found).containsExactlyInAnyOrderEntriesOf(mapOf("11" to null, "11110" to "11", "41" to null, "41110" to "41"))
        assertThat(resolved).containsExactly("11110", "41")
    }

    private fun connect(url: String): Connection = DriverManager.getConnection(url, user, password)

    private fun Connection.update(sql: String) {
        createStatement().use { it.execute(sql) }
    }

    private fun Connection.count(sql: String): Long =
        createStatement().use { st -> st.executeQuery(sql).use { rs -> rs.next(); rs.getLong(1) } }
}
