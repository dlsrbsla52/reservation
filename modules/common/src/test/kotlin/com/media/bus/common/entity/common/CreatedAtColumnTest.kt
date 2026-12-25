package com.media.bus.common.entity.common

import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.*

@DisplayName("createdAtColumn — 생성 시각 칸")
class CreatedAtColumnTest {

    object HistoryProbeTable : BaseTable("history_probe") {

        val createdAt = createdAtColumn()
    }

    @Test
    fun `값을 주지 않으면 넣은 시각이 created_at에 들어간다`() {
        val database = Database.connect("jdbc:h2:mem:${UUID.randomUUID()};DB_CLOSE_DELAY=-1", driver = "org.h2.Driver")
        val before = Instant.now().truncatedTo(ChronoUnit.MICROS)

        val stored = transaction(database) {
            SchemaUtils.create(HistoryProbeTable)
            HistoryProbeTable.insert { }
            HistoryProbeTable.selectAll().single()[HistoryProbeTable.createdAt]
        }

        assertThat(HistoryProbeTable.createdAt.name).isEqualTo("created_at")
        assertThat(stored.toInstant()).isBetween(before, Instant.now())
    }
}
