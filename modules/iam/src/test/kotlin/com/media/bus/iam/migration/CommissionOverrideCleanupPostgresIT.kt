package com.media.bus.iam.migration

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

/** 테스트 계약 정산 비율 오버라이드 정리 changelog(V012)의 행 수 상한 검증 (실제 PostgreSQL 필요, 기본 비활성) */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named = "IAM_IT_JDBC_URL", matches = ".+")
@DisplayName("테스트 계약 정산 비율 오버라이드 정리 changelog PostgreSQL 검증")
class CommissionOverrideCleanupPostgresIT {

    private val adminUrl: String = System.getenv("IAM_IT_JDBC_URL")
    private val user: String = System.getenv("IAM_IT_DB_USER") ?: "postgres"
    private val password: String = System.getenv("IAM_IT_DB_PASSWORD") ?: "it"

    @Test
    fun `오버라이드가 상한을 넘으면 V012 에서 멈추고 아무것도 지우지 않는다`() {
        val url = prepare("iam_cleanup_it_override", overrides = OVERRIDE_LIMIT + 1, contractHistories = 1)

        val ex = assertThrows<Exception> { migrate(url, FULL) }

        assertThat(messageChain(ex)).contains("테스트 데이터 상한")
        connect(url).use {
            assertThat(it.counts()).containsExactly(OVERRIDE_LIMIT + 1L, 1L, DEFAULT_HISTORIES, 1L)
            assertThat(it.count("SELECT COUNT(*) FROM databasechangelog WHERE id = 'V012-1'")).isZero()
        }
    }

    @Test
    fun `계약 오버라이드 이력이 상한을 넘으면 V012 에서 멈추고 아무것도 지우지 않는다`() {
        val url = prepare("iam_cleanup_it_history", overrides = 1, contractHistories = CONTRACT_HISTORY_LIMIT + 1)

        val ex = assertThrows<Exception> { migrate(url, FULL) }

        assertThat(messageChain(ex)).contains("테스트 데이터 상한")
        connect(url).use {
            assertThat(it.counts()).containsExactly(1L, CONTRACT_HISTORY_LIMIT + 1L, DEFAULT_HISTORIES, 1L)
        }
    }

    @Test
    fun `상한 이하이면 오버라이드와 계약 오버라이드 이력만 지우고 기본율과 기본율 이력은 남긴다`() {
        val url = prepare("iam_cleanup_it_clear", overrides = OVERRIDE_LIMIT, contractHistories = CONTRACT_HISTORY_LIMIT)

        migrate(url, FULL)

        connect(url).use {
            assertThat(it.counts()).containsExactly(0L, 0L, DEFAULT_HISTORIES, 1L)
        }
    }

    /** V012 이전 상태에 오버라이드·계약 오버라이드 이력과 함께 남아야 할 기본율·기본율 이력을 넣는다. */
    private fun prepare(
        name: String,
        overrides: Int,
        contractHistories: Int,
    ): String {
        val url = freshDatabase(name)
        migrate(url, BEFORE_V012)
        connect(url).use {
            it.update(
                "INSERT INTO auth.contract_commission_override (id, contract_id, member_id, commission_rate, updated_by) " +
                    "SELECT gen_random_uuid(), gen_random_uuid(), gen_random_uuid(), $DUMMY_RATE, gen_random_uuid() FROM generate_series(1, $overrides)",
            )
            it.update(
                "INSERT INTO auth.commission_rate_history (id, member_id, contract_id, change_type, new_rate, changed_by) " +
                    "SELECT gen_random_uuid(), gen_random_uuid(), gen_random_uuid(), 'CONTRACT_OVERRIDE', $DUMMY_RATE, gen_random_uuid() FROM generate_series(1, $contractHistories)",
            )
            it.update(
                "INSERT INTO auth.commission_rate_history (id, member_id, change_type, new_rate, changed_by) " +
                    "SELECT gen_random_uuid(), gen_random_uuid(), 'DEFAULT_RATE', $DUMMY_RATE, gen_random_uuid() FROM generate_series(1, $DEFAULT_HISTORIES)",
            )
            it.update(
                "INSERT INTO auth.manager_commission (id, member_id, commission_rate) VALUES (gen_random_uuid(), gen_random_uuid(), $DUMMY_RATE)",
            )
        }

        return url
    }

    private fun Connection.counts(): List<Long> = listOf(
        count("SELECT COUNT(*) FROM auth.contract_commission_override"),
        count("SELECT COUNT(*) FROM auth.commission_rate_history WHERE contract_id IS NOT NULL"),
        count("SELECT COUNT(*) FROM auth.commission_rate_history WHERE contract_id IS NULL"),
        count("SELECT COUNT(*) FROM auth.manager_commission"),
    )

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

        private const val BEFORE_V012 = "db/changelog-it/iam-before-v012.xml"
        private const val FULL = "db/changelog/iam/db.changelog-master.xml"
        private const val OVERRIDE_LIMIT = 50
        private const val CONTRACT_HISTORY_LIMIT = 200
        private const val DEFAULT_HISTORIES = 3L
        private const val DUMMY_RATE = "12.34"
    }
}
