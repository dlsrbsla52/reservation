package com.media.bus.content.service

import com.media.bus.common.time.seoulNow
import com.media.bus.content.ContentTestDatabase
import com.media.bus.content.dto.InquiryCreateRequest
import com.media.bus.content.dto.InquiryStatusCommand
import com.media.bus.content.dto.InquiryView
import com.media.bus.content.entity.InquiryTable
import com.media.bus.content.entity.enums.InquiryStatus
import com.media.bus.content.guard.InquiryRateLimiter
import com.media.bus.content.repository.InquiryRepository
import io.mockk.justRun
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.time.temporal.ChronoUnit
import java.util.*

/** 문의 처리 시각·처리자가 처음 완료한 값을 지키는지 요청마다 트랜잭션을 나눠 확인한다 */
@DisplayName("문의 처리 시각과 처리자")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class InquiryHandlingSpecTest {

    private lateinit var database: Database
    private val rateLimiter = mockk<InquiryRateLimiter>()
    private val service = InquiryService(InquiryRepository(), rateLimiter)
    private val firstAdmin = UUID.randomUUID()
    private val secondAdmin = UUID.randomUUID()

    @BeforeAll
    fun setup() {
        database = ContentTestDatabase.connect("inquiry-handling-spec")
        justRun { rateLimiter.check(any()) }
    }

    @BeforeEach
    fun reset() {
        ContentTestDatabase.clear(database)
    }

    @Test
    fun `완료한 문의의 메모만 다른 관리자가 고치면 처리 시각과 처리자는 처음 값 그대로다`() {
        val id = receive("문의")
        changeStatus(id, "DONE", "첫 메모", firstAdmin)
        moveHandledAt(id, 10)
        val before = read(id)

        changeStatus(id, "DONE", "고친 메모", secondAdmin)

        val after = read(id)
        assertThat(before.handledAt).isNotNull()
        assertThat(after.handledAt).isEqualTo(before.handledAt)
        assertThat(after.handledById).isEqualTo(firstAdmin)
        assertThat(after.adminMemo).isEqualTo("고친 메모")
        assertThat(after.status).isEqualTo(InquiryStatus.DONE)
    }

    @Test
    fun `같은 관리자가 완료한 문의의 메모를 고쳐도 처리 시각은 처음 값 그대로다`() {
        val id = receive("문의")
        changeStatus(id, "DONE", "첫 메모", firstAdmin)
        moveHandledAt(id, 10)
        val before = read(id)

        changeStatus(id, "DONE", "고친 메모", firstAdmin)

        val after = read(id)
        assertThat(before.handledAt).isNotNull()
        assertThat(after.handledAt).isEqualTo(before.handledAt)
        assertThat(after.handledById).isEqualTo(firstAdmin)
        assertThat(after.adminMemo).isEqualTo("고친 메모")
    }

    @Test
    fun `처음 완료한 뒤 보관 기간이 지난 문의는 메모를 나중에 고쳤어도 파기된다`() {
        val expired = receive("기간 지난 문의")
        val kept = receive("기간 남은 문의")
        listOf(expired, kept).forEach { changeStatus(it, "DONE", "첫 메모", firstAdmin) }
        moveHandledAt(expired, 91)
        moveHandledAt(kept, 89)
        listOf(expired, kept).forEach { changeStatus(it, "DONE", "고친 메모", secondAdmin) }

        val deleted = transaction(database) { service.purgeHandledBefore(seoulNow().minusDays(90)) }

        assertThat(deleted).isEqualTo(1)
        assertThat(readAll().map { it.id }).containsExactly(kept)
    }

    @Test
    fun `완료한 문의를 접수로 되돌리면 처리 시각과 처리자가 비워진다`() {
        val id = receive("문의")
        changeStatus(id, "DONE", "첫 메모", firstAdmin)

        changeStatus(id, "RECEIVED", null, secondAdmin)

        val after = read(id)
        assertThat(after.status).isEqualTo(InquiryStatus.RECEIVED)
        assertThat(after.handledAt).isNull()
        assertThat(after.handledById).isNull()
    }

    @Test
    fun `접수로 되돌린 문의를 다시 완료하면 그때의 시각과 관리자가 들어간다`() {
        val id = receive("문의")
        changeStatus(id, "DONE", "첫 메모", firstAdmin)
        moveHandledAt(id, 10)
        changeStatus(id, "RECEIVED", null, firstAdmin)

        changeStatus(id, "DONE", null, secondAdmin)

        val after = read(id)
        assertThat(after.status).isEqualTo(InquiryStatus.DONE)
        assertThat(after.handledAt).isCloseTo(seoulNow(), within(1, ChronoUnit.MINUTES))
        assertThat(after.handledById).isEqualTo(secondAdmin)
    }

    @Test
    fun `접수 상태의 문의에 메모만 남기면 처리 시각과 처리자는 비어 있다`() {
        val id = receive("문의")

        changeStatus(id, "RECEIVED", "확인 중", firstAdmin)

        val after = read(id)
        assertThat(after.status).isEqualTo(InquiryStatus.RECEIVED)
        assertThat(after.adminMemo).isEqualTo("확인 중")
        assertThat(after.handledAt).isNull()
        assertThat(after.handledById).isNull()
    }

    private fun receive(name: String): UUID {
        transaction(database) { service.create(request(name), null) }

        return readAll().single { it.name == name }.id
    }

    private fun changeStatus(
        id: UUID,
        status: String,
        memo: String?,
        adminId: UUID,
    ) {
        transaction(database) { service.changeStatus(id, InquiryStatusCommand(status, memo), adminId) }
    }

    private fun moveHandledAt(inquiryId: UUID, daysAgo: Long) {
        transaction(database) {
            InquiryTable.update({ InquiryTable.id eq inquiryId }) { it[handledAt] = seoulNow().minusDays(daysAgo) }
        }
    }

    private fun read(id: UUID): InquiryView = transaction(database) { service.get(id) }

    private fun readAll(): List<InquiryView> = transaction(database) { service.getAdminPage(null, 0, 20).items }

    private fun request(name: String) = InquiryCreateRequest(
        name = name,
        phone = "010-0000-0000",
        email = "user@example.com",
        content = "광고 단가 문의드립니다.",
        privacyAgreed = true,
    )
}
