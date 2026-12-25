package com.media.bus.content.migration

import com.media.bus.common.test.PostgresTestDatabase
import liquibase.Liquibase
import liquibase.database.DatabaseFactory
import liquibase.database.jvm.JdbcConnection
import liquibase.resource.ClassLoaderResourceAccessor
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.catchThrowable
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.sql.Connection
import java.sql.DriverManager
import java.util.*

/** 이미지 키 유니크 마이그레이션이 중복이 없으면 인덱스를 만들고, 있으면 어느 칸인지 알리며 멈추는지 실제 PostgreSQL로 확인한다(CONTENT_IT_JDBC_URL이 없으면 건너뜀) */
@Timeout(120)
@DisplayName("이미지 키 유니크 마이그레이션 PostgreSQL 검증")
class ImageKeyUniqueMigrationPostgresIT {

    private lateinit var postgres: PostgresTestDatabase

    @BeforeEach
    fun setUp() {
        postgres = PostgresTestDatabase.create("CONTENT", "content_image_key_migration_it", "db/changelog/content/V001__content_tables.xml")
    }

    @AfterEach
    fun tearDown() {
        if (::postgres.isInitialized) postgres.close()
    }

    @Test
    fun `중복이 없으면 세 칸에 유효한 유니크 인덱스가 생기고 데이터는 그대로다`() {
        insertPortfolio("portfolio/a.webp", "portfolio/a_thumb.webp")
        insertPortfolio("portfolio/b.webp", "portfolio/b.webp")
        insertNotice("notice/a.webp")
        insertNotice("notice/b.webp")
        val before = rows()

        migrate()

        assertThat(validUniqueIndexes()).containsExactlyInAnyOrderElementsOf(EXPECTED_INDEXES)
        assertThat(rows()).isEqualTo(before)
    }

    @ParameterizedTest
    @ValueSource(strings = [IMAGE_KEY, THUMBNAIL_KEY, NOTICE_IMAGE_KEY])
    fun `중복이 있으면 그 칸과 중복이라는 말을 알리며 실패하고 데이터는 그대로다`(column: String) {
        insertDuplicates(column)
        val before = rows()

        val error = catchThrowable { migrate() }

        val messages = generateSequence(error) { it.cause }.mapNotNull { it.message }.joinToString("\n")
        assertThat(messages).contains(column, "중복")
        assertThat(rows()).isEqualTo(before)
    }

    @ParameterizedTest
    @ValueSource(strings = [IMAGE_KEY, THUMBNAIL_KEY, NOTICE_IMAGE_KEY])
    fun `중복으로 실패한 뒤 중복을 없애고 다시 돌리면 성공한다`(column: String) {
        insertDuplicates(column)
        assertThat(catchThrowable { migrate() }).isNotNull()
        val name = column.substringAfterLast('.')
        execute("UPDATE ${column.substringBeforeLast('.')} SET $name = $name || '-' || id")

        migrate()

        assertThat(validUniqueIndexes()).containsExactlyInAnyOrderElementsOf(EXPECTED_INDEXES)
    }

    private fun migrate() {
        connect().use { connection ->
            val database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(JdbcConnection(connection))
            Liquibase("db/changelog/content/db.changelog-master.xml", ClassLoaderResourceAccessor(), database).update("")
        }
    }

    /** [column]만 겹치는 두 행을 넣는다 */
    private fun insertDuplicates(column: String) {
        when (column) {
            IMAGE_KEY -> listOf("a", "b").forEach { insertPortfolio("portfolio/same.webp", "portfolio/${it}_thumb.webp") }
            THUMBNAIL_KEY -> listOf("a", "b").forEach { insertPortfolio("portfolio/$it.webp", "portfolio/same_thumb.webp") }
            else -> repeat(2) { insertNotice("notice/same.webp") }
        }
    }

    private fun insertPortfolio(imageKey: String, thumbnailKey: String) {
        execute(
            "INSERT INTO content.portfolio (id, title, category, image_key, thumbnail_key, sort_order) VALUES (?, '항목', 'ETC', ?, ?, 1)",
            UUID.randomUUID(),
            imageKey,
            thumbnailKey,
        )
    }

    private fun insertNotice(imageKey: String) {
        val noticeId = UUID.randomUUID()
        execute("INSERT INTO content.notice (id, title, body, published_at) VALUES (?, '공지', '본문', now())", noticeId)
        execute(
            "INSERT INTO content.notice_image (id, notice_id, image_key, sort_order) VALUES (?, ?, ?, 0)",
            UUID.randomUUID(),
            noticeId,
            imageKey,
        )
    }

    /** 포트폴리오·공지·공지 이미지의 모든 행 */
    private fun rows(): List<String> = listOf("portfolio", "notice", "notice_image").flatMap { table ->
        query("SELECT t::text FROM content.$table t ORDER BY t.id")
    }

    /** 조건 없이 칸 하나에 걸린 유효한 이미지 키 유니크 인덱스를 "이름=스키마.테이블.칸"으로 돌려준다 */
    private fun validUniqueIndexes(): List<String> = query(
        """
        SELECT x.relname || '=' || n.nspname || '.' || t.relname || '.' || a.attname
        FROM pg_index i
        JOIN pg_class x ON x.oid = i.indexrelid
        JOIN pg_class t ON t.oid = i.indrelid
        JOIN pg_namespace n ON n.oid = t.relnamespace
        JOIN pg_attribute a ON a.attrelid = t.oid AND a.attnum = i.indkey[0]
        WHERE n.nspname = 'content' AND a.attname IN ('image_key', 'thumbnail_key')
          AND i.indisunique AND i.indisvalid AND i.indnkeyatts = 1 AND i.indpred IS NULL
        """.trimIndent(),
    )

    private fun query(sql: String): List<String> = connect().use { connection ->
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

    private fun execute(sql: String, vararg params: Any) {
        connect().use { connection ->
            connection.prepareStatement(sql).use { statement ->
                params.forEachIndexed { index, param -> statement.setObject(index + 1, param) }
                statement.executeUpdate()
            }
        }
    }

    private fun connect(): Connection = DriverManager.getConnection(postgres.url, postgres.user, postgres.password)

    private companion object {

        const val IMAGE_KEY = "content.portfolio.image_key"
        const val THUMBNAIL_KEY = "content.portfolio.thumbnail_key"
        const val NOTICE_IMAGE_KEY = "content.notice_image.image_key"

        val EXPECTED_INDEXES = listOf(
            "uk_portfolio_image_key=$IMAGE_KEY",
            "uk_portfolio_thumbnail_key=$THUMBNAIL_KEY",
            "uk_notice_image_image_key=$NOTICE_IMAGE_KEY",
        )
    }
}
