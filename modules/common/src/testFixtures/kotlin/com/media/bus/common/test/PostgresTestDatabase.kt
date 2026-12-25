package com.media.bus.common.test

import liquibase.Liquibase
import liquibase.database.DatabaseFactory
import liquibase.database.jvm.JdbcConnection
import liquibase.resource.ClassLoaderResourceAccessor
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.slf4j.LoggerFactory
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * ## `*PostgresIT`가 쓰는 전용 DB
 *
 * 환경변수가 가리키는 서버에 테스트 전용 DB를 새로 만든다. 환경변수의 DB 자체에는 아무것도 쓰지 않는다.
 * 이름 뒤에 임의 값을 붙이므로 같은 테스트를 동시에 여러 번 돌려도 서로의 DB를 건드리지 않는다.
 *
 * [close]가 DB를 지운다. 부르지 않은 DB는 JVM이 끝날 때 지운다. JVM이 강제로 종료되면 DB가 남는다.
 *
 * | 환경변수 | 기본값 |
 * |---|---|
 * | `{접두사}_IT_JDBC_URL` | 없음. 비어 있으면 테스트를 건너뛴다 |
 * | `{접두사}_IT_DB_USER` | `postgres` |
 * | `{접두사}_IT_DB_PASSWORD` | `it` |
 */
class PostgresTestDatabase private constructor(
    private val serverUrl: String,
    private val databaseName: String,
    val user: String,
    val password: String,
) : AutoCloseable {

    val url: String = "${serverUrl.substringBeforeLast('/')}/$databaseName"

    /** [changelog]에서 아직 적용하지 않은 changeset을 적용한다. */
    fun migrate(changelog: String) {
        connect(url).use { connection ->
            val database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(JdbcConnection(connection))
            Liquibase(changelog, ClassLoaderResourceAccessor(), database).update("")
        }
    }

    /** 남은 연결을 끊고 DB를 지운다. 이미 지웠으면 아무 일도 하지 않는다. */
    override fun close() {
        executeOnServer("DROP DATABASE IF EXISTS $databaseName WITH (FORCE)")
        remaining.remove(this)
    }

    private fun executeOnServer(sql: String) {
        connect(serverUrl).use { connection -> connection.createStatement().use { it.executeUpdate(sql) } }
    }

    private fun connect(target: String): Connection = DriverManager.getConnection(target, user, password)

    companion object {

        private const val MAX_IDENTIFIER_LENGTH = 63
        private const val SUFFIX_LENGTH = 12
        private val DATABASE_NAME = Regex("[a-z][a-z0-9_]*")

        private val log = LoggerFactory.getLogger(PostgresTestDatabase::class.java)

        /** 만들었지만 아직 지우지 않은 DB. */
        private val remaining = ConcurrentHashMap.newKeySet<PostgresTestDatabase>()

        init {
            Runtime.getRuntime().addShutdownHook(Thread { closeRemaining() })
        }

        /**
         * [name] 뒤에 임의 값을 붙인 DB를 만들고 [changelog]를 적용한다. null이면 빈 DB로 둔다.
         *
         * `@BeforeAll`에서 부르면 환경변수가 없을 때 클래스 전체를 건너뛴다(`@EnabledIfEnvironmentVariable`과 같은 결과).
         *
         * @param envPrefix 환경변수 접두사. 예: `STOP` → `STOP_IT_JDBC_URL`
         * @param name DB 이름의 앞부분. 소문자·숫자·밑줄만 쓴다. 임의 값이 잘리지 않도록 50자까지만 쓰고 나머지는 버린다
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
                serverUrl = serverUrl,
                databaseName = uniqueName(name),
                user = System.getenv("${envPrefix}_IT_DB_USER") ?: "postgres",
                password = System.getenv("${envPrefix}_IT_DB_PASSWORD") ?: "it",
            )
            database.executeOnServer("CREATE DATABASE ${database.databaseName}")
            // changelog 적용이 실패해도 지워지도록 적용하기 전에 넣는다.
            remaining.add(database)
            changelog?.let(database::migrate)

            return database
        }

        /** PostgreSQL은 63자를 넘는 이름의 뒤를 말없이 자른다. 임의 값이 잘리지 않게 앞부분을 줄인다. */
        private fun uniqueName(name: String): String {
            val suffix = UUID.randomUUID().toString().replace("-", "").take(SUFFIX_LENGTH)

            return "${name.take(MAX_IDENTIFIER_LENGTH - SUFFIX_LENGTH - 1)}_$suffix"
        }

        /** 지우지 못한 DB가 있어도 나머지를 계속 지운다. 테스트 결과는 이미 정해졌으므로 실패는 로그로만 남긴다. */
        private fun closeRemaining() {
            remaining.toList().forEach { database ->
                try {
                    database.close()
                } catch (e: SQLException) {
                    log.warn("테스트 DB를 지우지 못했다: {}", database.databaseName, e)
                }
            }
        }
    }
}
