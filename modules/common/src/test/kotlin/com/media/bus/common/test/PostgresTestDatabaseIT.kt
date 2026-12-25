package com.media.bus.common.test

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.sql.Connection
import java.sql.DriverManager

/** `*PostgresIT`용 DB 도우미가 DB를 서로 겹치지 않게 만들고 남김없이 지우는지 실제 PostgreSQL로 확인한다(`COMMON_IT_JDBC_URL`이 없으면 건너뜀) */
@Timeout(120)
@DisplayName("PostgresTestDatabase — 테스트 DB 만들기와 지우기")
class PostgresTestDatabaseIT {

    private val created = mutableListOf<PostgresTestDatabase>()

    @AfterEach
    fun tearDown() {
        created.forEach { it.close() }
    }

    @Test
    fun `같은 이름으로 두 번 만들면 서로 다른 DB가 둘 다 살아 있고 표를 나눠 쓰지 않는다`() {
        val first = create(NAME)
        execute(first, "CREATE TABLE only_in_first (id int)")
        val second = create(NAME)
        execute(second, "CREATE TABLE only_in_second (id int)")

        assertThat(second.url).isNotEqualTo(first.url)
        assertThat(actualName(second)).isNotEqualTo(actualName(first))
        assertThat(tables(first)).containsExactly("only_in_first")
        assertThat(tables(second)).containsExactly("only_in_second")
    }

    @Test
    fun `닫으면 그 DB만 지워지고 다른 DB는 남는다`() {
        val closed = create(NAME)
        val remaining = create(NAME)
        val closedName = actualName(closed)
        val remainingName = actualName(remaining)
        assertThat(databases(remaining)).contains(closedName, remainingName)

        closed.close()

        assertThat(databases(remaining)).contains(remainingName).doesNotContain(closedName)
    }

    @Test
    fun `다른 연결이 열려 있어도 닫으면 지워진다`() {
        val closed = create(NAME)
        val observer = create(NAME)
        val closedName = actualName(closed)

        connect(closed).use { open ->
            assertThat(open.isValid(VALID_TIMEOUT_SECONDS)).isTrue()

            closed.close()

            assertThat(databases(observer)).doesNotContain(closedName)
        }
    }

    @Test
    fun `이미 닫은 DB를 다시 닫아도 예외가 없다`() {
        val closed = create(NAME)
        val observer = create(NAME)
        val closedName = actualName(closed)
        closed.close()

        assertThatCode { closed.close() }.doesNotThrowAnyException()

        assertThat(databases(observer)).contains(actualName(observer)).doesNotContain(closedName)
    }

    // PostgreSQL은 63자를 넘는 이름을 오류 없이 잘라 쓰고, 접속할 때도 같은 규칙으로 잘라 준다.
    // 그래서 접속이 되는지만 보면 잘린 것을 모른다. 서버가 아는 이름을 url의 이름과 비교한다.
    @Test
    fun `이름이 40자여도 잘리지 않아 실제 DB 이름이 url의 이름과 같고 63자 이하다`() {
        assertThat(LONG_NAME).hasSize(40)

        val first = create(LONG_NAME)
        val second = create(LONG_NAME)

        val names = listOf(first, second).map(::actualName)
        assertThat(names).isEqualTo(listOf(first, second).map(::nameInUrl))
        assertThat(names).doesNotHaveDuplicates()
        assertThat(names).allSatisfy { name ->
            assertThat(name).startsWith(LONG_NAME)
            assertThat(name.length).isLessThanOrEqualTo(MAX_IDENTIFIER_LENGTH)
        }
    }

    private fun create(name: String): PostgresTestDatabase = PostgresTestDatabase.create("COMMON", name, null).also(created::add)

    private fun nameInUrl(database: PostgresTestDatabase): String = database.url.substringAfterLast('/').substringBefore('?')

    /** 서버가 알려 주는 DB 이름 */
    private fun actualName(database: PostgresTestDatabase): String = query(database, "SELECT current_database()").single()

    /** [observer]에 접속해서 본 서버의 모든 DB 이름 */
    private fun databases(observer: PostgresTestDatabase): List<String> = query(observer, "SELECT datname FROM pg_database")

    private fun tables(database: PostgresTestDatabase): List<String> =
        query(database, "SELECT tablename FROM pg_tables WHERE schemaname = 'public' ORDER BY tablename")

    private fun query(database: PostgresTestDatabase, sql: String): List<String> = connect(database).use { connection ->
        connection.createStatement().use { statement ->
            statement.executeQuery(sql).use { rows ->
                buildList {
                    while (rows.next()) {
                        add(rows.getString(1))
                    }
                }
            }
        }
    }

    private fun execute(database: PostgresTestDatabase, sql: String) {
        connect(database).use { connection -> connection.createStatement().use { it.executeUpdate(sql) } }
    }

    private fun connect(database: PostgresTestDatabase): Connection =
        DriverManager.getConnection(database.url, database.user, database.password)

    private companion object {

        const val NAME = "common_test_database_it"
        const val LONG_NAME = "common_test_database_long_name_forty_it_"
        const val MAX_IDENTIFIER_LENGTH = 63
        const val VALID_TIMEOUT_SECONDS = 5
    }
}
