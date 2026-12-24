package com.media.bus.content.service

import com.media.bus.content.ContentTestDatabase
import com.media.bus.content.entity.FaqTable
import com.media.bus.content.entity.enums.FaqCategory
import com.media.bus.content.repository.FaqRepository
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.time.OffsetDateTime
import java.util.*

/** 정렬 순서와 생성 시각이 같은 FAQ의 순서가 id 역순으로 고정되는지 확인한다 */
@DisplayName("FAQ 정렬")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class FaqSortSpecTest {

    private lateinit var database: Database
    private val service = FaqService(FaqRepository())

    @BeforeAll
    fun setup() {
        database = ContentTestDatabase.connect("faq-sort-spec")
    }

    @BeforeEach
    fun reset() {
        ContentTestDatabase.clear(database)
    }

    @Test
    fun `정렬 순서와 생성 시각이 같은 FAQ는 공개와 관리자 목록 모두 id 역순이다`() {
        transaction(database) { listOf(3, 7, 1, 5, 8, 2, 6, 4).forEach { insertFaq(it, faqVisible = it != 5) } }

        val publicIds = transaction(database) { service.getPublicList().map { it.id } }
        val adminIds = transaction(database) { service.getAdminList().map { it.id } }

        assertThat(publicIds).containsExactlyElementsOf(listOf(8, 7, 6, 4, 3, 2, 1).map(::faqId))
        assertThat(adminIds).containsExactlyElementsOf(listOf(8, 7, 6, 5, 4, 3, 2, 1).map(::faqId))
    }

    @Test
    fun `id보다 정렬 순서와 생성 시각을 먼저 본다`() {
        transaction(database) {
            insertFaq(4, order = 2)
            insertFaq(2, order = 1, created = CREATED_AT.plusDays(1))
            insertFaq(1, order = 1)
            insertFaq(3, order = 1, created = CREATED_AT.plusDays(1))
        }

        val publicIds = transaction(database) { service.getPublicList().map { it.id } }
        val adminIds = transaction(database) { service.getAdminList().map { it.id } }

        val expected = listOf(1, 3, 2, 4).map(::faqId)
        assertThat(publicIds).containsExactlyElementsOf(expected)
        assertThat(adminIds).containsExactlyElementsOf(expected)
    }

    private fun insertFaq(
        number: Int,
        order: Int = 1,
        created: OffsetDateTime = CREATED_AT,
        faqVisible: Boolean = true,
    ) {
        FaqTable.insert {
            it[id] = faqId(number)
            it[category] = FaqCategory.MEDIA
            it[question] = "질문 $number"
            it[answer] = "답변 $number"
            it[sortOrder] = order
            it[visible] = faqVisible
            it[createdAt] = created
        }
    }

    private fun faqId(number: Int): UUID = UUID.fromString("01960000-0000-7000-8000-00000000000$number")

    private companion object {

        val CREATED_AT: OffsetDateTime = OffsetDateTime.parse("2026-01-01T09:00:00+09:00")
    }
}
