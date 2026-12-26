package com.media.bus.reservation.booking.service

import com.media.bus.common.result.type.CommonResult
import com.media.bus.reservation.booking.dto.BookingBoardRow
import com.media.bus.reservation.booking.dto.BookingBoardStatus
import com.media.bus.reservation.booking.dto.PartnerBookingSettingView
import com.media.bus.reservation.booking.dto.SlotState
import com.media.bus.reservation.booking.entity.enums.BookingAction
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.reservation.hold.HoldProperties
import com.media.bus.reservation.reservation.result.ReservationResult
import com.media.bus.reservation.support.*
import com.media.bus.reservation.support.InMemoryHoldGate.Mode
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.*
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource
import java.time.OffsetDateTime
import java.time.temporal.ChronoUnit
import java.util.*

/** 기본 유지 기간 설정과 만료 없는 부킹. 설정은 DB에 하나라 테스트마다 비운 뒤 시작한다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(60)
@DisplayName("파트너 부킹 기본 유지 기간")
class PartnerBookingHoldSettingSpecTest {

    private val env = BookingTestEnv.h2()

    private val limited = BookingTestEnv.h2(HoldProperties(maxActivePerAgency = 2))

    private val admin = UUID.randomUUID()
    private val agency = UUID.randomUUID()
    private val startDate = today().plusDays(30)

    @BeforeEach
    fun reset() = listOf(env, limited).forEach {
        it.clearSetting()
        it.redis.mode = Mode.NORMAL
        it.redis.blockNext(0)
    }

    @AfterAll
    fun tearDown() = listOf(env, limited).forEach { it.close() }

    private fun now(): OffsetDateTime = OffsetDateTime.now(KST)

    /** 만료 일시가 [from]과 [to] 사이에 정해진 [days]일 뒤인지 확인한다 */
    private fun assertDaysLater(
        actual: OffsetDateTime?,
        days: Long,
        from: OffsetDateTime,
        to: OffsetDateTime,
    ) {
        assertThat(actual).isNotNull()
        assertThat(actual?.toInstant())
            .isBetween(from.plusDays(days).minusSeconds(1).toInstant(), to.plusDays(days).plusSeconds(1).toInstant())
    }

    @Test
    fun `한 번도 저장하지 않은 설정은 만료 없음이고 저장한 관리자와 시각이 없다`() {
        assertThat(env.bookings.findSetting()).isEqualTo(PartnerBookingSettingView(null, null, null))
    }

    @Test
    fun `설정이 비어 있으면 신청한 부킹은 만료 일시가 없고 신청 결과와 이력에도 없다`() {
        val neverSaved = env.applyOne(agency, env.stop())
        env.bookings.updateSetting(admin, 5)
        env.bookings.updateSetting(admin, null)
        val clearedAgain = env.applyOne(agency, env.stop())

        listOf(neverSaved, clearedAgain).forEach { item ->
            item.assertBooked()
            val id = checkNotNull(item.bookingId)
            assertThat(item.holdExpiresAt).isNull()
            assertThat(env.saved(id).holdExpiresAt).isNull()
            assertThat(env.historyOf(id).single().holdExpiresAt).isNull()
        }
    }

    @Test
    fun `설정이 비어 있으면 승인한 부킹도 만료 일시가 없다`() {
        env.bookings.updateSetting(admin, 5)
        val id = env.book(agency, env.stop())
        assertThat(env.saved(id).holdExpiresAt).isNotNull()
        env.bookings.updateSetting(admin, null)

        env.approveAll(id)

        assertThat(env.saved(id).status).isEqualTo(ReservationStatus.APPROVED)
        assertThat(env.saved(id).holdExpiresAt).isNull()
        assertThat(env.historyOf(id).last().action).isEqualTo(BookingAction.APPROVED)
        assertThat(env.historyOf(id).last().holdExpiresAt).isNull()
    }

    @Test
    fun `만료 없는 부킹의 정류장은 정류장 상태에서 잡힘이고 우리 회사면 우리 부킹이다`() {
        val pendingStop = env.stop()
        val approvedStop = env.stop()
        val pending = env.book(agency, pendingStop)
        val approved = env.bookApproved(agency, approvedStop)
        val stopIds = listOf(pendingStop.id, approvedStop.id)

        val ours = env.bookings.findSlotStates(stopIds, startDate, agency)
        val others = env.bookings.findSlotStates(stopIds, startDate, UUID.randomUUID())

        assertThat(ours[pendingStop.id]).isEqualTo(SlotState.Ours(pending, ReservationStatus.PENDING, null))
        assertThat(ours[approvedStop.id]).isEqualTo(SlotState.Ours(approved, ReservationStatus.APPROVED, null))
        assertThat(others.values).containsOnly(SlotState.Booked).hasSize(2)
    }

    @Test
    fun `만료 없는 부킹은 현황판에 나온다`() {
        val keyword = "만료없음${UUID.randomUUID().toString().take(8)}"
        val pendingStop = env.stop("$keyword 신청")
        val approvedStop = env.stop("$keyword 완료")
        env.book(agency, pendingStop)
        env.bookApproved(agency, approvedStop)

        val page = env.bookings.findBoard(keyword, agency, 0, 20)

        assertThat(page.items).containsExactlyInAnyOrder(
            BookingBoardRow(pendingStop.id, pendingStop.arsNo, pendingStop.stopName, true, BookingBoardStatus.PENDING, null),
            BookingBoardRow(approvedStop.id, approvedStop.arsNo, approvedStop.stopName, true, BookingBoardStatus.APPROVED, null),
        )
        assertThat(page.totalCnt).isEqualTo(2)
    }

    @Test
    fun `만료 없는 부킹은 한도에 들어간다`() {
        val company = UUID.randomUUID()
        limited.bookApproved(company, limited.stop())
        limited.book(company, limited.stop())

        val item = limited.applyOne(company, limited.stop())

        item.assertFailed(ReservationResult.RESERVATION_LIMIT_EXCEEDED)
        assertThat(limited.savedBy(company).map { it.holdExpiresAt }).hasSize(2).allMatch { it == null }
        assertThat(limited.bookings.findQuota(company).used).isEqualTo(2)
    }

    @ParameterizedTest
    @EnumSource(Mode::class, names = ["NORMAL", "DOWN"])
    fun `만료 없는 부킹의 정류장은 남이 신청하면 R0016이고 회원이 예약하면 R0007이다`(mode: Mode) {
        env.redis.mode = mode
        val pendingStop = env.stop().also { env.book(agency, it) }
        val approvedStop = env.stop().also { env.bookApproved(agency, it) }

        listOf(pendingStop, approvedStop).forEach { stop ->
            env.applyOne(UUID.randomUUID(), stop).assertFailed(ReservationResult.STOP_ALREADY_BOOKED)
            assertThat(env.reserve(UUID.randomUUID(), stop).errorCode).isEqualTo(ReservationResult.STOP_ALREADY_HELD.code)
            assertThat(env.savedOn(stop)).hasSize(1)
        }
    }

    @Test
    fun `스케줄러가 돌아도 만료 없는 부킹은 그대로다`() {
        val pending = env.book(agency, env.stop())
        val approved = env.bookApproved(agency, env.stop())

        env.reservations.expireOverdueHolds()

        assertThat(env.saved(pending).status).isEqualTo(ReservationStatus.PENDING)
        assertThat(env.saved(approved).status).isEqualTo(ReservationStatus.APPROVED)
        assertThat(env.historyOf(pending)).hasSize(1)
        assertThat(env.historyOf(approved)).hasSize(2)
    }

    @ParameterizedTest
    @ValueSource(ints = [1, 5, 365])
    fun `설정이 N일이면 신청한 때부터 N일 뒤에 만료된다`(days: Int) {
        env.bookings.updateSetting(admin, days)
        val before = now()

        val item = env.applyOne(agency, env.stop())

        val after = now()
        item.assertBooked()
        val saved = env.saved(checkNotNull(item.bookingId))
        assertDaysLater(saved.holdExpiresAt, days.toLong(), before, after)
        assertThat(item.holdExpiresAt).isCloseTo(saved.holdExpiresAt, within(1, ChronoUnit.MILLIS))
        assertThat(env.historyOf(saved.id).single().holdExpiresAt).isCloseTo(saved.holdExpiresAt, within(1, ChronoUnit.MILLIS))
    }

    @Test
    fun `승인하면 신청 때의 만료는 버리고 승인한 때의 설정으로 다시 센다`() {
        env.bookings.updateSetting(admin, 5)
        val id = env.book(agency, env.stop())
        env.bookings.updateSetting(admin, 3)
        val before = now()

        env.approveAll(id)

        val after = now()
        val saved = env.saved(id)
        assertDaysLater(saved.holdExpiresAt, 3, before, after)
        assertThat(env.historyOf(id).last().holdExpiresAt).isCloseTo(saved.holdExpiresAt, within(1, ChronoUnit.MILLIS))
    }

    @Test
    fun `설정을 바꿔도 이미 있는 부킹의 만료 일시는 그대로다`() {
        val noExpiry = env.book(agency, env.stop())
        env.bookings.updateSetting(admin, 5)
        val pending = env.book(agency, env.stop())
        val approved = env.bookApproved(agency, env.stop())
        val ids = listOf(noExpiry, pending, approved)
        val before = ids.map { env.saved(it).holdExpiresAt }

        env.bookings.updateSetting(admin, 10)
        val afterDays = ids.map { env.saved(it).holdExpiresAt }
        env.bookings.updateSetting(admin, null)
        val afterNone = ids.map { env.saved(it).holdExpiresAt }

        assertThat(before[0]).isNull()
        assertThat(before.drop(1)).doesNotContainNull()
        assertThat(afterDays).isEqualTo(before)
        assertThat(afterNone).isEqualTo(before)
    }

    @ParameterizedTest
    @ValueSource(ints = [0, 366, -1])
    fun `기본 유지 기간이 1에서 365일이 아니면 400이고 설정은 그대로다`(days: Int) {
        env.bookings.updateSetting(admin, 5)
        val before = env.bookings.findSetting()

        assertRejected(CommonResult.VALIDATION_FAIL) { env.bookings.updateSetting(UUID.randomUUID(), days) }

        assertThat(env.bookings.findSetting()).isEqualTo(before)
    }

    @Test
    fun `기본 유지 기간을 바꾸면 앞뒤 일수가 나오고 바꾼 관리자와 시각이 남는다`() {
        val editor = UUID.randomUUID()

        val first = env.bookings.updateSetting(admin, 365)
        val second = env.bookings.updateSetting(admin, 1)
        val before = now()
        val third = env.bookings.updateSetting(editor, null)
        val after = now()

        assertThat(listOf(first, second, third).flatMap { it.before.keys + it.after.keys }).containsOnly("defaultHoldDays")
        assertThat(listOf(first, second, third).map { it.before["defaultHoldDays"] to it.after["defaultHoldDays"] })
            .containsExactly(null to "365", "365" to "1", "1" to null)
        val setting = env.bookings.findSetting()
        assertThat(setting.defaultHoldDays).isNull()
        assertThat(setting.updatedBy).isEqualTo(editor)
        assertThat(setting.updatedAt?.toInstant()).isBetween(before.minusSeconds(1).toInstant(), after.plusSeconds(1).toInstant())
    }

    @Test
    fun `저장한 일수는 다시 읽어도 같다`() {
        env.bookings.updateSetting(admin, 1)
        val one = env.bookings.findSetting().defaultHoldDays
        env.bookings.updateSetting(admin, 365)
        val max = env.bookings.findSetting().defaultHoldDays

        assertThat(listOf(one, max)).containsExactly(1, 365)
        assertThat(env.bookings.findSetting().updatedBy).isEqualTo(admin)
    }

    @ParameterizedTest
    @ValueSource(ints = [3, 0])
    fun `회원 예약은 설정과 상관없이 7일 뒤에 만료된다`(days: Int) {
        if (days > 0) env.bookings.updateSetting(admin, days)
        val before = now()

        val id = env.reserved(UUID.randomUUID(), env.stop())

        assertSevenDaysLater(env.saved(id).holdExpiresAt, before, now())
    }
}
