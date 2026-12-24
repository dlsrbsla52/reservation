package com.media.bus.common.persistence

import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.LikePattern
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.like
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.util.*

/** 검색어의 LIKE 특수 문자를 글자 그대로 찾는지 실제 쿼리로 확인한다. */
@DisplayName("containsPattern·startsWithPattern")
class LikePatternsTest {

    private object LikeProbeTable : Table("like_probe") {

        val label = varchar("label", 50)
    }

    private lateinit var database: Database

    @BeforeEach
    fun setUp() {
        database = Database.connect("jdbc:h2:mem:${UUID.randomUUID()};DB_CLOSE_DELAY=-1", driver = "org.h2.Driver")
        transaction(database) {
            SchemaUtils.create(LikeProbeTable)
            LABELS.forEach { value -> LikeProbeTable.insert { it[label] = value } }
        }
    }

    @Test
    fun `포함 검색은 앞과 뒤와 가운데를 모두 찾는다`() {
        assertThat(search { containsPattern("강남") }).containsExactlyInAnyOrder("강남역", "서울강남역", "신강남")
    }

    @Test
    fun `앞부분 검색은 그 글자로 시작하는 값만 찾는다`() {
        assertThat(search { startsWithPattern("강남") }).containsExactly("강남역")
    }

    @Test
    fun `퍼센트와 밑줄과 이스케이프 문자는 글자 그대로 찾는다`() {
        assertThat(search { containsPattern("0%") }).containsExactly("50%할인")
        assertThat(search { containsPattern("a_b") }).containsExactly("a_b")
        assertThat(search { containsPattern("c\\d") }).containsExactly("c\\d")
        assertThat(search { startsWithPattern("50%") }).containsExactly("50%할인")
        assertThat(search { startsWithPattern("a_") }).containsExactly("a_b")
        assertThat(search { startsWithPattern("c\\") }).containsExactly("c\\d")
    }

    private fun search(pattern: () -> LikePattern): List<String> = transaction(database) {
        LikeProbeTable.selectAll().where { LikeProbeTable.label like pattern() }.map { it[LikeProbeTable.label] }
    }

    private companion object {

        val LABELS = listOf("강남역", "서울강남역", "신강남", "50%할인", "500할인", "a_b", "axb", "c\\d", "cd")
    }
}
