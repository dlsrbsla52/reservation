package com.media.bus.reservation.booking.service

import com.media.bus.reservation.booking.dto.BookingContactView
import com.media.bus.reservation.reservation.result.ReservationResult
import com.media.bus.reservation.support.BookingTestEnv
import com.media.bus.reservation.support.KST
import com.media.bus.reservation.support.assertFailed
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.Timeout
import java.time.OffsetDateTime
import java.util.*

/** 직원이 마지막 신청에 쓴 담당자(lastContact). 그 직원이 저장한 가장 최근 부킹의 담당자이고 동료의 것은 주지 않는다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(60)
@DisplayName("직원이 마지막 신청에 쓴 담당자")
class PartnerBookingLastContactSpecTest {

    private val env = BookingTestEnv.h2()

    @AfterAll
    fun tearDown() = env.close()

    /** 담당자를 넣어 신청하고 부킹 ID를 돌려준다 */
    private fun applyWith(
        agencyId: UUID,
        requesterId: UUID,
        name: String,
        phone: String,
        email: String,
    ): UUID = checkNotNull(
        env.apply(agencyId, env.stop(), requesterId = requesterId, contactName = name, contactPhone = phone, contactEmail = email)
            .items.single().bookingId,
    )

    @Test
    fun `그 직원이 가장 최근에 저장한 부킹의 담당자를 주고 같은 회사 동료와 다른 회사의 것은 섞지 않는다`() {
        val agency = UUID.randomUUID()
        val staff = UUID.randomUUID()
        val colleague = UUID.randomUUID()
        val now = OffsetDateTime.now(KST)
        val latest = applyWith(agency, staff, "나중 담당", "010-2222-2222", "later@example.com")
        val earlier = applyWith(agency, staff, "처음 담당", "010-1111-1111", "first@example.com")
        env.setCreatedAt(earlier, now.minusHours(2))
        env.setCreatedAt(latest, now.minusHours(1))
        applyWith(agency, colleague, "동료 담당", "010-3333-3333", "colleague@example.com").also { env.setCreatedAt(it, now) }
        applyWith(UUID.randomUUID(), staff, "다른 회사 담당", "010-4444-4444", "other@example.com").also { env.setCreatedAt(it, now) }

        assertThat(env.bookings.findLastContact(agency, staff))
            .isEqualTo(BookingContactView("나중 담당", "010-2222-2222", "later@example.com"))
        assertThat(env.bookings.findLastContact(agency, colleague))
            .isEqualTo(BookingContactView("동료 담당", "010-3333-3333", "colleague@example.com"))
    }

    @Test
    fun `신청한 적이 없거나 신청이 모두 저장되지 않았으면 null이다`() {
        val agency = UUID.randomUUID()
        val staff = UUID.randomUUID()
        val held = env.stop().also { env.book(UUID.randomUUID(), it) }

        assertThat(env.bookings.findLastContact(agency, staff)).isNull()

        env.apply(agency, held, requesterId = staff, contactName = "실패 담당").items.single()
            .assertFailed(ReservationResult.STOP_ALREADY_BOOKED)

        assertThat(env.bookings.findLastContact(agency, staff)).isNull()
    }
}
