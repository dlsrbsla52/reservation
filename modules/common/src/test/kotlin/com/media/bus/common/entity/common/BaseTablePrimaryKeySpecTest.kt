package com.media.bus.common.entity.common

import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.dao.java.UUIDEntityClass
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.batchInsert
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.util.*

/**
 * ## 넣는 방법과 상관없이 PK가 UUID 버전 7인지 확인한다
 *
 * Exposed `UUIDTable`의 기본값은 버전 7이 아니므로, id를 주지 않은 DSL insert도 `BaseTable`이 정한 값을 써야 한다.
 */
@DisplayName("BaseTable — PK 기본값")
class BaseTablePrimaryKeySpecTest {

    object KeyProbeTable : BaseTable("key_probe") {

        val label = varchar("label", 50)
    }

    class KeyProbeEntity(
        id: EntityID<UUID>,
    ) : BaseEntity(id) {

        companion object : UUIDEntityClass<KeyProbeEntity>(KeyProbeTable)

        var label by KeyProbeTable.label
    }

    private lateinit var database: Database

    @BeforeEach
    fun setUp() {
        database = Database.connect("jdbc:h2:mem:${UUID.randomUUID()};DB_CLOSE_DELAY=-1", driver = "org.h2.Driver")
        transaction(database) { SchemaUtils.create(KeyProbeTable) }
    }

    @Test
    fun `id 없이 DSL insert로 넣은 행의 PK는 UUID 버전 7이다`() {
        transaction(database) {
            KeyProbeTable.insert { it[label] = "a" }
        }

        assertThat(storedIds().map { it.version() }).containsExactly(7)
    }

    @Test
    fun `id 없이 batchInsert로 넣은 행의 PK는 서로 다른 UUID 버전 7이다`() {
        transaction(database) {
            KeyProbeTable.batchInsert(listOf("a", "b", "c")) { text -> this[KeyProbeTable.label] = text }
        }

        val ids = storedIds()
        assertThat(ids).hasSize(3).doesNotHaveDuplicates()
        assertThat(ids).allMatch { it.version() == 7 }
    }

    @Test
    fun `DAO new에 id를 주지 않아도 PK는 UUID 버전 7이다`() {
        val entityId = transaction(database) {
            val probe = KeyProbeEntity.new { label = "a" }
            probe.flush()

            probe.id.value
        }

        assertThat(entityId.version()).isEqualTo(7)
        assertThat(storedIds()).containsExactly(entityId)
    }

    @Test
    fun `DAO new에 id를 주면 그 값이 PK가 된다`() {
        val givenId = UUID.fromString("11111111-2222-4333-8444-555555555555")

        transaction(database) {
            KeyProbeEntity.new(givenId) { label = "a" }
        }

        assertThat(storedIds()).containsExactly(givenId)
    }

    private fun storedIds(): List<UUID> = transaction(database) {
        KeyProbeTable.selectAll().map { it[KeyProbeTable.id].value }
    }
}
