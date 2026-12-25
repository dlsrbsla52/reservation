package com.media.bus.common.entity.common

import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.SqlLogger
import org.jetbrains.exposed.v1.core.Transaction
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.statements.StatementContext
import org.jetbrains.exposed.v1.dao.flushCache
import org.jetbrains.exposed.v1.dao.java.UUIDEntityClass
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.*

/**
 * ## DAO 엔티티를 고치면 `updated_at`이 따라 바뀌는지 확인한다
 *
 * 시각 차이를 sleep으로 만들지 않고, 만든 시각·고친 시각을 먼 과거로 미리 넣어 둔 행을 고쳐서 비교한다.
 */
@DisplayName("DateBaseEntity — updatedAt 자동 갱신")
class DateBaseEntityUpdatedAtSpecTest {

    object AuditProbeTable : DateBaseTable("audit_probe") {

        val label = varchar("label", 50)
    }

    class AuditProbeEntity(
        id: EntityID<UUID>,
    ) : DateBaseEntity(id, AuditProbeTable) {

        companion object : UUIDEntityClass<AuditProbeEntity>(AuditProbeTable)

        var label by AuditProbeTable.label
    }

    private data class StoredRow(
        val label: String,
        val createdAt: Instant,
        val updatedAt: Instant,
    )

    private lateinit var database: Database

    @BeforeEach
    fun setUp() {
        database = Database.connect("jdbc:h2:mem:${UUID.randomUUID()};DB_CLOSE_DELAY=-1", driver = "org.h2.Driver")
        transaction(database) { SchemaUtils.create(AuditProbeTable) }
    }

    @Test
    fun `엔티티의 칸을 바꾸고 단건으로 flush하면 updated_at이 바꾼 시각이 된다`() {
        val rowId = insertPastRow("before")
        val startedAt = Instant.now()

        transaction(database) {
            val probe = AuditProbeEntity[rowId]
            probe.label = "after"
            probe.flush()
        }

        val stored = readRow(rowId)
        assertThat(stored.label).isEqualTo("after")
        assertThat(stored.createdAt).isEqualTo(PAST.toInstant())
        assertRecent(stored.updatedAt, startedAt)
    }

    @Test
    fun `여러 엔티티를 바꾸고 트랜잭션을 끝내면 바뀐 행만 updated_at이 바뀐다`() {
        val changedIds = listOf("a", "b", "c").map(::insertPastRow)
        val loadedOnlyId = insertPastRow("loaded")
        val untouchedId = insertPastRow("untouched")
        val startedAt = Instant.now()

        transaction(database) {
            assertThat(AuditProbeEntity[loadedOnlyId].label).isEqualTo("loaded")
            changedIds.map { AuditProbeEntity[it] }.forEach { it.label += "-changed" }
        }

        assertThat(changedIds.map { readRow(it).label }).containsExactly("a-changed", "b-changed", "c-changed")
        changedIds.forEach { assertRecent(readRow(it).updatedAt, startedAt) }
        assertThat(readRow(loadedOnlyId).updatedAt).isEqualTo(PAST.toInstant())
        assertThat(readRow(untouchedId).updatedAt).isEqualTo(PAST.toInstant())
    }

    @Test
    fun `호출자가 updatedAt을 직접 넣으면 단건과 묶음 모두 그 값이 저장된다`() {
        val singleId = insertPastRow("single")
        val batchId = insertPastRow("batch")

        transaction(database) {
            val single = AuditProbeEntity[singleId]
            single.label = "single-changed"
            single.updatedAt = GIVEN
            single.flush()

            val batch = AuditProbeEntity[batchId]
            batch.label = "batch-changed"
            batch.updatedAt = GIVEN
        }

        assertThat(readRow(singleId)).isEqualTo(StoredRow("single-changed", PAST.toInstant(), GIVEN.toInstant()))
        assertThat(readRow(batchId)).isEqualTo(StoredRow("batch-changed", PAST.toInstant(), GIVEN.toInstant()))
    }

    @Test
    fun `같은 값을 대입하면 updated_at이 그대로다`() {
        val singleId = insertPastRow("single")
        val batchId = insertPastRow("batch")

        transaction(database) {
            val single = AuditProbeEntity[singleId]
            single.label = "single"
            single.flush()

            AuditProbeEntity[batchId].label = "batch"
        }

        assertThat(readRow(singleId).updatedAt).isEqualTo(PAST.toInstant())
        assertThat(readRow(batchId).updatedAt).isEqualTo(PAST.toInstant())
    }

    @Test
    fun `만든 직후 INSERT 전에 고치면 INSERT 한 번으로 저장되고 두 시각이 모두 채워진다`() {
        val statements = mutableListOf<String>()
        val startedAt = Instant.now()

        val rowId = transaction(database) {
            addLogger(
                object : SqlLogger {
                    override fun log(context: StatementContext, transaction: Transaction) {
                        statements += context.sql(transaction).uppercase()
                    }
                },
            )
            val probe = AuditProbeEntity.new { label = "first" }
            probe.label = "second"
            flushCache()

            probe.id.value
        }

        assertThat(statements.filter { it.startsWith("INSERT") }).hasSize(1)
        assertThat(statements.filter { it.startsWith("UPDATE") }).isEmpty()

        val stored = readRow(rowId)
        assertThat(stored.label).isEqualTo("second")
        assertRecent(stored.createdAt, startedAt)
        assertRecent(stored.updatedAt, startedAt)
    }

    @Test
    fun `같은 트랜잭션에서 INSERT 뒤에 고치면 updated_at만 바뀌고 created_at은 그대로다`() {
        val startedAt = Instant.now()

        val rowId = transaction(database) {
            val probe = AuditProbeEntity.new { label = "first" }
            flushCache()
            // 방금 넣은 행의 두 시각을 과거로 돌려, 뒤이은 수정이 무엇을 바꾸는지 드러나게 한다.
            AuditProbeTable.update({ AuditProbeTable.id eq probe.id }) {
                it[createdAt] = PAST
                it[updatedAt] = PAST
            }
            probe.label = "second"

            probe.id.value
        }

        val stored = readRow(rowId)
        assertThat(stored.label).isEqualTo("second")
        assertThat(stored.createdAt).isEqualTo(PAST.toInstant())
        assertRecent(stored.updatedAt, startedAt)
    }

    @Test
    fun `flush 뒤 엔티티에서 읽은 updatedAt이 DB 값과 같다`() {
        val singleId = insertPastRow("single")
        val batchId = insertPastRow("batch")
        val startedAt = Instant.now()

        transaction(database) {
            val single = AuditProbeEntity[singleId]
            single.label = "single-changed"
            single.flush()

            val batch = AuditProbeEntity[batchId]
            batch.label = "batch-changed"
            flushCache()

            assertRecent(single.updatedAt.toInstant(), startedAt)
            assertRecent(batch.updatedAt.toInstant(), startedAt)
            assertThat(single.updatedAt.toInstant()).isEqualTo(readRow(singleId).updatedAt)
            assertThat(batch.updatedAt.toInstant()).isEqualTo(readRow(batchId).updatedAt)
        }
    }

    /** 만든 시각과 고친 시각이 모두 [PAST]인 행을 DSL로 넣는다. */
    private fun insertPastRow(text: String): UUID {
        val rowId = UuidV7.generate()
        transaction(database) {
            AuditProbeTable.insert {
                it[id] = rowId
                it[label] = text
                it[createdAt] = PAST
                it[updatedAt] = PAST
            }
        }

        return rowId
    }

    private fun readRow(rowId: UUID): StoredRow = transaction(database) {
        val row = AuditProbeTable.selectAll().where { AuditProbeTable.id eq rowId }.single()

        StoredRow(
            label = row[AuditProbeTable.label],
            createdAt = row[AuditProbeTable.createdAt].toInstant(),
            updatedAt = row[AuditProbeTable.updatedAt].toInstant(),
        )
    }

    /** DB 칸의 시각 정밀도 차이를 감안해 앞뒤 1초를 허용한다. 비교 대상인 [PAST]·[GIVEN]과는 몇 년 차이다. */
    private fun assertRecent(actual: Instant, startedAt: Instant) {
        assertThat(actual).isBetween(startedAt.minusSeconds(1), Instant.now().plusSeconds(1))
    }

    private companion object {

        val PAST: OffsetDateTime = OffsetDateTime.of(2020, 1, 2, 3, 4, 5, 0, ZoneOffset.UTC)
        val GIVEN: OffsetDateTime = OffsetDateTime.of(2021, 6, 7, 8, 9, 10, 0, ZoneOffset.UTC)
    }
}
