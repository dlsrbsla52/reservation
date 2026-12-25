package com.media.bus.iam.migration

import com.media.bus.common.test.PostgresTestDatabase
import liquibase.Liquibase
import liquibase.database.DatabaseFactory
import liquibase.database.jvm.JdbcConnection
import liquibase.resource.ClassLoaderResourceAccessor
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException

/** 이메일 소문자 인덱스 changelog(V017)를 실제 PostgreSQL로 확인한다(기본 비활성). 테스트마다 DB를 새로 만든다 */
@EnabledIfEnvironmentVariable(named = "IAM_IT_JDBC_URL", matches = ".+")
@DisplayName("회원 이메일 소문자 인덱스 changelog PostgreSQL 검증")
class MemberLowerEmailIndexPostgresIT {

    private lateinit var database: PostgresTestDatabase

    @BeforeEach
    fun setUp() {
        database = PostgresTestDatabase.create("IAM", "iam_it_lower_email", CHANGELOG)
    }

    @AfterEach
    fun tearDown() {
        if (::database.isInitialized) database.close()
    }

    @Test
    fun `처음부터 적용하면 유일하지 않고 유효한 lower(email) 인덱스가 있고 대소문자만 다른 이메일을 둘 다 넣을 수 있다`() {
        connect().use {
            assertThat(it.indexState()).containsExactly(VALID_NOT_UNIQUE)
            assertThat(it.query("SELECT pg_get_indexdef(to_regclass('auth.$INDEX'))").single())
                .contains("ON auth.member ")
                .containsPattern("lower\\(\\(?email")

            it.insertCaseOnlyDuplicates()

            assertThat(it.query("SELECT email FROM auth.member WHERE lower(email) = 'same@example.com'"))
                .containsExactlyInAnyOrder("same@example.com", "Same@Example.com")
        }
    }

    @Test
    fun `회원이 많으면 lower(email) 조회가 이 인덱스를 쓴다`() {
        connect().use {
            it.execute(
                "INSERT INTO auth.member (id, login_id, password, email, phone_number, member_name) " +
                    "SELECT gen_random_uuid(), 'bulk_' || n, 'encoded', 'Bulk' || n || '@example.com', '01000000000', '테스트' " +
                    "FROM generate_series(1, 5000) n",
            )
            it.execute("ANALYZE auth.member")

            val plan = it.query("EXPLAIN SELECT * FROM auth.member WHERE lower(email) = 'bulk2500@example.com'")

            assertThat(plan.joinToString("\n")).contains(INDEX)
        }
    }

    @Test
    fun `앞선 실패로 INVALID 인덱스가 남아 있어도 다시 적용하면 유효한 인덱스가 된다`() {
        connect().use {
            assertThat(it.query("DELETE FROM databasechangelog WHERE id = 'V017-1' AND filename = '$V017_FILE' RETURNING id"))
                .describedAs("V017 적용 이력")
                .containsExactly("V017-1")
            it.execute("DROP INDEX auth.$INDEX")
            it.insertCaseOnlyDuplicates()
            assertThatThrownBy { it.execute("CREATE UNIQUE INDEX CONCURRENTLY $INDEX ON auth.member (lower(email))") }
                .isInstanceOf(SQLException::class.java)
            assertThat(it.indexState()).describedAs("실패로 남은 인덱스").containsExactly("unique=true, valid=false")
        }

        migrate()

        connect().use {
            assertThat(it.indexState()).containsExactly(VALID_NOT_UNIQUE)
            assertThat(it.query("SELECT id FROM databasechangelog WHERE id = 'V017-1' AND filename = '$V017_FILE'")).hasSize(1)
        }
    }

    private fun Connection.indexState(): List<String> = query(
        "SELECT 'unique=' || indisunique || ', valid=' || indisvalid FROM pg_index WHERE indexrelid = to_regclass('auth.$INDEX')",
    )

    private fun Connection.insertCaseOnlyDuplicates() = execute(
        "INSERT INTO auth.member (id, login_id, password, email, phone_number, member_name) VALUES " +
            "(gen_random_uuid(), 'same_1', 'encoded', 'same@example.com', '01000000000', '테스트'), " +
            "(gen_random_uuid(), 'same_2', 'encoded', 'Same@Example.com', '01000000000', '테스트')",
    )

    private fun migrate() {
        connect().use { connection ->
            val target = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(JdbcConnection(connection))
            Liquibase(CHANGELOG, ClassLoaderResourceAccessor(), target).update("")
        }
    }

    private fun connect(): Connection = DriverManager.getConnection(database.url, database.user, database.password)

    private fun Connection.execute(sql: String) {
        createStatement().use { it.execute(sql) }
    }

    private fun Connection.query(sql: String): List<String> = createStatement().use { statement ->
        statement.executeQuery(sql).use { rows -> generateSequence { if (rows.next()) rows.getString(1) else null }.toList() }
    }

    private companion object {

        const val CHANGELOG = "db/changelog/iam/db.changelog-master.xml"
        const val V017_FILE = "db/changelog/iam/V017__member_lower_email_index.xml"
        const val INDEX = "idx_member_lower_email"
        const val VALID_NOT_UNIQUE = "unique=false, valid=true"
    }
}
