package com.media.bus.reservation.booking.service

import com.media.bus.common.result.type.CommonResult
import com.media.bus.reservation.booking.dto.ConfirmNotes
import com.media.bus.reservation.booking.entity.BookingConfirmItemTable
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.support.*
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.time.OffsetDateTime
import java.util.*

/** 반려와 가부킹 취소의 사유, 확정 줄 글자 칸을 같은 값으로 저장할 때의 규칙 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(60)
@DisplayName("파트너 부킹 관리자 입력 규칙")
class PartnerBookingInputRuleSpecTest {

    private val env = BookingTestEnv.h2()
    private val firstAdmin = UUID.randomUUID()
    private val secondAdmin = UUID.randomUUID()
    private val notes = ConfirmNotes(creativeNote = "시안 확인", reportNote = null, replacementNote = "교체 예정", note = "비고")

    @AfterAll
    fun tearDown() = env.close()

    private fun reasonOf(value: String): String = if (value == TOO_LONG) "가".repeat(501) else value

    /** 확정 줄을 마지막으로 고친 관리자와 일시 */
    private fun lastUpdateOf(bookingId: UUID): Pair<UUID, OffsetDateTime> = env.tx {
        BookingConfirmItemTable.selectAll()
            .where { BookingConfirmItemTable.reservationId eq bookingId }
            .single()
            .let { it[BookingConfirmItemTable.updatedBy] to it[BookingConfirmItemTable.updatedAt] }
    }

    /** 첫 관리자가 글자 칸을 하루 전에 채운 확정 부킹 */
    private fun confirmedWithNotes(): UUID {
        val id = env.bookConfirmed(UUID.randomUUID(), env.stop())
        env.bookings.changeConfirmNotes(firstAdmin, id, notes)
        env.tx {
            BookingConfirmItemTable.update({ BookingConfirmItemTable.reservationId eq id }) {
                it[updatedAt] = OffsetDateTime.now(KST).minusDays(1)
            }
        }

        return id
    }

    @ParameterizedTest
    @ValueSource(strings = ["", " ", TOO_LONG])
    fun `반려 사유가 공백이거나 501자면 00260이고 부킹과 이력이 그대로다`(reason: String) {
        val id = env.book(UUID.randomUUID(), env.stop())

        env.assertRejectedWithoutChange(id, CommonResult.VALIDATION_FAIL) { env.bookings.reject(secondAdmin, id, reasonOf(reason)) }
    }

    @ParameterizedTest
    @ValueSource(strings = ["", " ", TOO_LONG])
    fun `가부킹 취소 사유가 공백이거나 501자면 00260이고 부킹과 이력이 그대로다`(reason: String) {
        val id = env.bookApproved(UUID.randomUUID(), env.stop())

        env.assertRejectedWithoutChange(id, CommonResult.VALIDATION_FAIL) { env.bookings.cancelApproval(secondAdmin, id, reasonOf(reason)) }
    }

    @Test
    fun `반려와 가부킹 취소의 사유는 500자까지 된다`() {
        val reason = "가".repeat(500)
        val pending = env.book(UUID.randomUUID(), env.stop())
        val approved = env.bookApproved(UUID.randomUUID(), env.stop())

        env.bookings.reject(secondAdmin, pending, reason)
        env.bookings.cancelApproval(secondAdmin, approved, reason)

        assertThat(listOf(pending, approved).map { env.saved(it).status }).containsOnly(ReservationStatus.REJECTED)
        assertThat(listOf(pending, approved).map { env.historyOf(it).last().reason }).containsOnly(reason)
    }

    @Test
    fun `글자 칸을 지금과 같은 값으로 저장하면 바뀐 칸이 없고 고친 관리자와 일시가 그대로다`() {
        val id = confirmedWithNotes()
        val before = lastUpdateOf(id)

        val result = env.bookings.changeConfirmNotes(secondAdmin, id, notes.copy())

        assertThat(result.change.changedFields).isEmpty()
        assertThat(before.first).isEqualTo(firstAdmin)
        assertThat(lastUpdateOf(id)).isEqualTo(before)
        assertThat(env.currentItem(id)?.notes).isEqualTo(notes)
    }

    @ParameterizedTest
    @ValueSource(strings = ["creativeNote", "reportNote", "replacementNote", "note"])
    fun `글자 칸이 한 칸이라도 다르면 고친 관리자와 일시가 새로 바뀐다`(field: String) {
        val id = confirmedWithNotes()
        val before = lastUpdateOf(id)
        val changed = when (field) {
            "creativeNote" -> notes.copy(creativeNote = "고친 값")
            "reportNote" -> notes.copy(reportNote = "고친 값")
            "replacementNote" -> notes.copy(replacementNote = "고친 값")
            else -> notes.copy(note = "고친 값")
        }

        val result = env.bookings.changeConfirmNotes(secondAdmin, id, changed)

        val (updatedBy, updatedAt) = lastUpdateOf(id)
        assertThat(result.change.changedFields).containsExactly(field)
        assertThat(updatedBy).isEqualTo(secondAdmin)
        assertThat(updatedAt).isAfter(before.second)
        assertThat(env.currentItem(id)?.notes).isEqualTo(changed)
    }

    private companion object {

        const val TOO_LONG = "501자"
    }
}
