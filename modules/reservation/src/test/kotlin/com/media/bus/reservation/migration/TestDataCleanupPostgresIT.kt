package com.media.bus.reservation.migration

import liquibase.Liquibase
import liquibase.database.DatabaseFactory
import liquibase.database.jvm.JdbcConnection
import liquibase.resource.ClassLoaderResourceAccessor
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import java.sql.Connection
import java.sql.DriverManager

/** 테스트 예약·계약 정리 changelog(V004)의 행 수 상한 검증 (실제 PostgreSQL 필요, 기본 비활성) */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named = "RESERVATION_IT_JDBC_URL", matches = ".+")
@DisplayName("테스트 예약·계약 정리 changelog PostgreSQL 검증")
class TestDataCleanupPostgresIT {

    private val adminUrl: String = System.getenv("RESERVATION_IT_JDBC_URL")
    private val user: String = System.getenv("RESERVATION_IT_DB_USER") ?: "postgres"
    private val password: String = System.getenv("RESERVATION_IT_DB_PASSWORD") ?: "it"

    @Test
    fun `예약이 상한을 넘으면 V004 에서 멈추고 예약과 계약을 지우지 않는다`() {
        val url = prepare("reservation_cleanup_it_reservation", reservations = RESERVATION_LIMIT + 1, contracts = 1)

        val ex = assertThrows<Exception> { migrate(url, FULL) }

        assertThat(messageChain(ex)).contains("테스트 데이터 상한").contains("수동으로 복구")
        connect(url).use {
            assertThat(it.counts()).containsExactly(RESERVATION_LIMIT + 1L, RESERVATION_LIMIT + 1L, 1L, 1L)
            assertThat(it.count("SELECT COUNT(*) FROM databasechangelog WHERE id = 'V004-1'")).isZero()
        }
    }

    @Test
    fun `계약이 상한을 넘으면 V004 에서 멈추고 예약과 계약을 지우지 않는다`() {
        val url = prepare("reservation_cleanup_it_contract", reservations = 1, contracts = CONTRACT_LIMIT + 1)

        val ex = assertThrows<Exception> { migrate(url, FULL) }

        assertThat(messageChain(ex)).contains("테스트 데이터 상한")
        connect(url).use {
            assertThat(it.counts()).containsExactly(1L, 1L, CONTRACT_LIMIT + 1L, CONTRACT_LIMIT + 1L)
        }
    }

    @Test
    fun `상한 이하이면 예약과 상담 이력과 계약과 계약 상세를 모두 비운다`() {
        val url = prepare("reservation_cleanup_it_clear", reservations = RESERVATION_LIMIT, contracts = CONTRACT_LIMIT)

        migrate(url, FULL)

        connect(url).use {
            assertThat(it.counts()).containsExactly(0L, 0L, 0L, 0L)
            assertThat(it.count("SELECT COUNT(*) FROM databasechangelog WHERE id = 'V004-1'")).isEqualTo(1)
        }
    }

    /** V004 이전 상태에 정류소마다 하나씩 예약(상담 이력 포함)과 계약(상세 포함)을 넣는다. */
    private fun prepare(
        name: String,
        reservations: Int,
        contracts: Int,
    ): String {
        val url = freshDatabase(name)
        migrate(url, BEFORE_V004)
        connect(url).use {
            it.update(
                "INSERT INTO reservation.reservation (id, member_id, stop_id, consultation_requested_at, desired_contract_start_date, status) " +
                    "SELECT gen_random_uuid(), gen_random_uuid(), gen_random_uuid(), now(), current_date, 'PENDING' FROM generate_series(1, $reservations)",
            )
            it.update(
                "INSERT INTO reservation.reservation_consultation (id, reservation_id, status) SELECT gen_random_uuid(), id, 'PENDING' FROM reservation.reservation",
            )
            it.update(
                "INSERT INTO reservation.contract (id, stop_id, contract_name, status, contract_start_date, contract_end_date) " +
                    "SELECT gen_random_uuid(), gen_random_uuid(), '테스트 계약', 'ACTIVE', now(), now() + interval '30 days' FROM generate_series(1, $contracts)",
            )
            it.update(
                "INSERT INTO reservation.contract_detail (id, contract_id, total_amount, payment_cycle, payment_method) " +
                    "SELECT gen_random_uuid(), id, 1234, 'MONTHLY', 'BANK_TRANSFER' FROM reservation.contract",
            )
        }

        return url
    }

    private fun Connection.counts(): List<Long> =
        listOf("reservation", "reservation_consultation", "contract", "contract_detail")
            .map { count("SELECT COUNT(*) FROM reservation.$it") }

    private fun freshDatabase(name: String): String {
        connect(adminUrl).use {
            it.update("DROP DATABASE IF EXISTS $name WITH (FORCE)")
            it.update("CREATE DATABASE $name")
        }

        return adminUrl.substringBeforeLast('/') + "/" + name
    }

    private fun migrate(url: String, changelog: String) {
        connect(url).use { connection ->
            val database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(JdbcConnection(connection))
            Liquibase(changelog, ClassLoaderResourceAccessor(), database).update("")
        }
    }

    private fun connect(url: String): Connection = DriverManager.getConnection(url, user, password)

    private fun Connection.update(sql: String) {
        createStatement().use { it.execute(sql) }
    }

    private fun Connection.count(sql: String): Long =
        createStatement().use { st -> st.executeQuery(sql).use { rs -> rs.next(); rs.getLong(1) } }

    private fun messageChain(ex: Throwable): String =
        generateSequence(ex) { it.cause }.mapNotNull { it.message }.joinToString(" | ")

    companion object {

        private const val BEFORE_V004 = "db/changelog-it/reservation-before-v004.xml"
        private const val FULL = "db/changelog/reservation/db.changelog-master.xml"
        private const val RESERVATION_LIMIT = 100
        private const val CONTRACT_LIMIT = 50
    }
}
