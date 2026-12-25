package com.media.bus.app.migration

import com.media.bus.common.test.PostgresTestDatabase
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.Table
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.Timeout
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider
import org.springframework.core.type.filter.AssignableTypeFilter
import java.net.URL
import java.sql.DriverManager

/** 빈 PostgreSQL에 루트 changelog 전체를 적용한 결과가 클래스패스의 모든 Exposed Table과 맞는지 확인한다(RESERVATION_IT_JDBC_URL이 없으면 건너뜀) */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(300)
@DisplayName("changelog와 Exposed Table 대조 PostgreSQL 검증")
class ChangelogSchemaPostgresIT {

    private data class DbColumn(
        val table: String,
        val name: String,
        val nullable: Boolean,
        val filledByDb: Boolean,
    )

    private lateinit var postgres: PostgresTestDatabase
    private lateinit var dbTables: Map<String, Map<String, DbColumn>>

    private val tableClasses: List<Class<*>> by lazy(::findTableClasses)
    private val tables: List<Table> by lazy { tableClasses.mapNotNull(::objectOf) }

    @BeforeAll
    fun setUp() {
        postgres = PostgresTestDatabase.create("RESERVATION", "app_changelog_schema_it", "db/changelog/db.changelog-master.xml")
        dbTables = readColumns().groupBy { it.table }.mapValues { (_, columns) -> columns.associateBy { it.name } }
    }

    @AfterAll
    fun tearDown() {
        if (::postgres.isInitialized) {
            postgres.close()
        }
    }

    @Test
    fun `도메인 모듈마다 Table을 찾았다(스캔 범위 확인)`() {
        val modules = tables.map { it.javaClass.name.removePrefix("$BASE_PACKAGE.").substringBefore('.') }.toSet()

        assertThat(tables).isNotEmpty()
        assertThat(modules).contains("iam", "stop", "reservation", "content")
    }

    @Test
    fun `Table을 상속한 구체 클래스는 모두 object라 검사할 수 있다`() {
        val uninspectable = tableClasses.filter { objectOf(it) == null }.map { it.name }

        assertThat(uninspectable).describedAs("object가 아니어서 changelog와 대조할 수 없는 Table").isEmpty()
    }

    @Test
    fun `Table의 모든 칸이 DB에 같은 이름으로 있다`() {
        val missing = tables.flatMap { table ->
            val dbColumns = dbTables[table.tableName].orEmpty()
            table.columns.filterNot { it.name in dbColumns }.map { "${table.tableName}.${it.name}" }
        }

        assertThat(missing).describedAs("Table에는 있지만 DB에 없는 칸").isEmpty()
    }

    @Test
    fun `Table과 DB의 null 허용 여부가 같다`() {
        val different = tables.flatMap { table ->
            val dbColumns = dbTables[table.tableName].orEmpty()
            table.columns.mapNotNull { column ->
                dbColumns[column.name]
                    ?.takeIf { it.nullable != column.columnType.nullable }
                    ?.let { "${table.tableName}.${column.name}(Table: ${nullText(column.columnType.nullable)}, DB: ${nullText(it.nullable)})" }
            }
        }

        assertThat(different).describedAs("null 허용 여부가 다른 칸").isEmpty()
    }

    @Test
    fun `Table이 모르는 DB 칸 가운데 INSERT를 실패시키는 칸이 없다`() {
        val blocking = tables.flatMap { table ->
            val known = table.columns.map { it.name }.toSet()
            dbTables[table.tableName].orEmpty().values
                .filter { it.name !in known && !it.nullable && !it.filledByDb }
                .map { "${it.table}.${it.name}" }
        }

        assertThat(blocking).describedAs("Table에 없는데 NOT NULL이고 기본값도 없는 DB 칸").isEmpty()
    }

    @Test
    fun `Table이 없는 DB 표는 이유를 적은 예외 목록과 정확히 같다`() {
        val mapped = tables.map { it.tableName }.toSet()
        val unmapped = dbTables.keys - LIQUIBASE_TABLES - mapped

        assertThat(unmapped)
            .describedAs("Table이 없는 DB 표. 예외 목록: $TABLES_WITHOUT_EXPOSED")
            .containsExactlyInAnyOrderElementsOf(TABLES_WITHOUT_EXPOSED.keys)
    }

    /** main 코드에서 Table을 상속한 구체 클래스를 중첩·지역 클래스까지 모두 찾는다 */
    private fun findTableClasses(): List<Class<*>> {
        val scanner = object : ClassPathScanningCandidateComponentProvider(false) {
            override fun isCandidateComponent(beanDefinition: AnnotatedBeanDefinition): Boolean = beanDefinition.metadata.isConcrete
        }
        scanner.addIncludeFilter(AssignableTypeFilter(Table::class.java))
        val testLocations = setOf(locationOf(javaClass), locationOf(PostgresTestDatabase::class.java))

        return scanner.findCandidateComponents(BASE_PACKAGE)
            .mapNotNull { it.beanClassName }
            .map { Class.forName(it, false, javaClass.classLoader) }
            .filterNot { locationOf(it) in testLocations }
            .sortedBy { it.name }
    }

    private fun locationOf(type: Class<*>): URL = type.protectionDomain.codeSource.location

    /** Kotlin object면 그 인스턴스를, 아니면 null을 돌려준다 */
    private fun objectOf(type: Class<*>): Table? {
        val field = type.declaredFields.firstOrNull { it.name == "INSTANCE" } ?: return null
        field.trySetAccessible()

        return field.get(null) as? Table
    }

    private fun nullText(nullable: Boolean): String = if (nullable) "NULL 허용" else "NOT NULL"

    /** 시스템 스키마를 뺀 모든 표의 칸. 기본값·identity·generated 칸은 DB가 값을 채우는 칸으로 본다 */
    private fun readColumns(): List<DbColumn> = DriverManager.getConnection(postgres.url, postgres.user, postgres.password).use { connection ->
        connection.createStatement().use { statement ->
            statement.executeQuery(COLUMNS_SQL).use { rows ->
                buildList {
                    while (rows.next()) {
                        add(
                            DbColumn(
                                table = rows.getString("table_name"),
                                name = rows.getString("column_name"),
                                nullable = rows.getBoolean("nullable"),
                                filledByDb = rows.getBoolean("filled_by_db"),
                            ),
                        )
                    }
                }
            }
        }
    }

    private companion object {

        const val BASE_PACKAGE = "com.media.bus"

        val LIQUIBASE_TABLES = setOf("public.databasechangelog", "public.databasechangeloglock")

        val TABLES_WITHOUT_EXPOSED = mapOf(
            "stop.stop_merge_map" to "정류장 중복 정리(stop V005)가 지운 줄과 남긴 줄의 짝을 적은 기록 표. changelog만 쓰고 앱은 읽지 않는다",
        )

        val COLUMNS_SQL =
            """
            SELECT c.table_schema || '.' || c.table_name AS table_name,
                   c.column_name,
                   c.is_nullable = 'YES' AS nullable,
                   (c.column_default IS NOT NULL OR c.is_identity = 'YES' OR c.is_generated = 'ALWAYS') AS filled_by_db
            FROM information_schema.columns c
            JOIN information_schema.tables t ON t.table_schema = c.table_schema AND t.table_name = c.table_name
            WHERE t.table_type = 'BASE TABLE' AND c.table_schema NOT IN ('pg_catalog', 'information_schema')
            ORDER BY c.table_schema, c.table_name, c.ordinal_position
            """.trimIndent()
    }
}
