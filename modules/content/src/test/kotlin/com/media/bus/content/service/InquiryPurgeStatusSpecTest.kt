package com.media.bus.content.service

import com.media.bus.common.time.seoulNow
import com.media.bus.content.ContentTestDatabase
import com.media.bus.content.entity.InquiryTable
import com.media.bus.content.entity.enums.InquiryStatus
import com.media.bus.content.guard.InquiryRateLimiter
import com.media.bus.content.repository.InquiryRepository
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.time.OffsetDateTime

/** 처리 시각이 남은 접수 문의는 파기하지 않는지 확인한다. 서비스로는 만들 수 없는 행이라 테이블에 바로 넣는다 */
@DisplayName("문의 파기의 상태 조건")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class InquiryPurgeStatusSpecTest {

    private lateinit var database: Database
    private val service = InquiryService(InquiryRepository(), mockk<InquiryRateLimiter>())

    @BeforeAll
    fun setup() {
        database = ContentTestDatabase.connect("inquiry-purge-status-spec")
    }

    @BeforeEach
    fun reset() {
        ContentTestDatabase.clear(database)
    }

    @Test
    fun `처리 시각이 보관 기간보다 오래됐어도 접수 상태면 남기고 같은 시각의 완료 문의만 파기한다`() {
        val now = seoulNow()
        val expired = now.minusDays(91)
        save("접수 문의", InquiryStatus.RECEIVED, expired)
        save("완료 문의", InquiryStatus.DONE, expired)

        val deleted = transaction(database) { service.purgeHandledBefore(now.minusDays(90)) }

        assertThat(deleted).isEqualTo(1)
        assertThat(names()).containsExactly("접수 문의")
    }

    private fun save(
        writer: String,
        state: InquiryStatus,
        handled: OffsetDateTime,
    ) {
        transaction(database) {
            InquiryTable.insert {
                it[InquiryTable.name] = writer
                it[InquiryTable.phone] = "010-0000-0000"
                it[InquiryTable.email] = "user@example.com"
                it[InquiryTable.content] = "더미 문의"
                it[InquiryTable.privacyAgreed] = true
                it[InquiryTable.status] = state
                it[InquiryTable.handledAt] = handled
            }
        }
    }

    private fun names(): List<String> = transaction(database) { InquiryTable.selectAll().map { it[InquiryTable.name] } }
}
