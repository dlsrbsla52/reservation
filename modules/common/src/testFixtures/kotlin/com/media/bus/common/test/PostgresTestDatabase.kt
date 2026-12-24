package com.media.bus.common.test

import liquibase.Liquibase
import liquibase.database.DatabaseFactory
import liquibase.database.jvm.JdbcConnection
import liquibase.resource.ClassLoaderResourceAccessor
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.sql.Connection
import java.sql.DriverManager

/**
 * ## `*PostgresIT`가 쓰는 전용 DB
 *
 * 환경변수가 가리키는 서버에 테스트 전용 DB를 새로 만든다. 환경변수의 DB 자체에는 아무것도 쓰지 않는다.
 *
 * | 환경변수 | 기본값 |
 * |---|---|
 * | `{접두사}_IT_JDBC_URL` | 없음. 비어 있으면 테스트를 건너뛴다 |
 * | `{접두사}_IT_DB_USER` | `postgres` |
 * | `{접두사}_IT_DB_PASSWORD` | `it` |
 */
class PostgresTestDatabase private constructor(
    val url: String,
    val user: String,
    val password: String,
) {

    companion object {

        private val DATABASE_NAME = Regex("[a-z][a-z0-9_]*")

        /**
         * [name] DB가 있으면 지우고 다시 만든 뒤 [changelog]를 적용한다. null이면 빈 DB로 둔다.
         *
         * `@BeforeAll`에서 부르면 환경변수가 없을 때 클래스 전체를 건너뛴다(`@EnabledIfEnvironmentVariable`과 같은 결과).
         *
         * @param envPrefix 환경변수 접두사. 예: `STOP` → `STOP_IT_JDBC_URL`
         * @param name DB 이름. 다른 테스트와 겹치지 않게 짓는다. 소문자·숫자·밑줄만 쓴다
         * @param changelog 클래스패스의 changelog 경로. 예: `db/changelog/stop/db.changelog-master.xml`
         */
        fun create(
            envPrefix: String,
            name: String,
            changelog: String?,
        ): PostgresTestDatabase {
            val serverUrl = System.getenv("${envPrefix}_IT_JDBC_URL").orEmpty()
            assumeTrue(serverUrl.isNotEmpty(), "${envPrefix}_IT_JDBC_URL 이 없어 건너뛴다")
            // 이름을 SQL에 그대로 넣으므로 식별자로 쓸 수 있는 글자만 받는다.
            assertTrue(DATABASE_NAME.matches(name), "DB 이름은 소문자·숫자·밑줄만 쓴다: $name")

            val database = PostgresTestDatabase(
                url = "${serverUrl.substringBeforeLast('/')}/$name",
                user = System.getenv("${envPrefix}_IT_DB_USER") ?: "postgres",
                password = System.getenv("${envPrefix}_IT_DB_PASSWORD") ?: "it",
            )
            database.connect(serverUrl).use { connection ->
                connection.createStatement().use {
                    it.executeUpdate("DROP DATABASE IF EXISTS $name WITH (FORCE)")
                    it.executeUpdate("CREATE DATABASE $name")
                }
            }
            changelog?.let(database::migrate)

            return database
        }
    }

    private fun migrate(changelog: String) {
        connect(url).use { connection ->
            val database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(JdbcConnection(connection))
            Liquibase(changelog, ClassLoaderResourceAccessor(), database).update("")
        }
    }

    private fun connect(target: String): Connection = DriverManager.getConnection(target, user, password)
}
