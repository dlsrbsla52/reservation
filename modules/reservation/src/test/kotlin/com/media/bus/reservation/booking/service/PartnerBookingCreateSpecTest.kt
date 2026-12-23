package com.media.bus.reservation.booking.service

import com.media.bus.common.result.type.CommonResult
import com.media.bus.reservation.booking.dto.SlotState
import com.media.bus.reservation.booking.entity.enums.BookingAction
import com.media.bus.reservation.booking.entity.enums.BookingActorType
import com.media.bus.reservation.contract.entity.enums.ContractStatus
import com.media.bus.reservation.reservation.dto.response.StopInfo
import com.media.bus.reservation.reservation.entity.enums.BookingChannel
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.reservation.hold.HoldProperties
import com.media.bus.reservation.reservation.result.ReservationResult
import com.media.bus.reservation.support.*
import com.media.bus.reservation.support.InMemoryHoldGate.Mode
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.*
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource
import java.time.LocalDate
import java.time.YearMonth
import java.util.*

/** 파트너 신청의 저장 규칙과 실패 코드. 동시에 몰리는 경우는 PartnerBookingPostgresIT가 본다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(60)
@DisplayName("파트너 부킹 신청")
class PartnerBookingCreateSpecTest {

    private val env = BookingTestEnv.h2()

    private val limited = BookingTestEnv.h2(HoldProperties(maxActivePerAgency = 2))

    private val agency = UUID.randomUUID()
    private val startDate = today().plusDays(30)

    @BeforeEach
    fun resetRedis() = listOf(env, limited).forEach {
        it.redis.mode = Mode.NORMAL
        it.redis.blockNext(0)
    }

    @AfterAll
    fun tearDown() = listOf(env, limited).forEach { it.close() }

    @Test
    fun `신청하면 가부킹 신청으로 저장되고 설정이 비어 있으면 만료가 없으며 신청 이력이 한 줄 남는다`() {
        val stop = env.stop()
        val requester = UUID.randomUUID()

        val item = env.apply(agency, stop, requesterId = requester).items.single()

        item.assertBooked()
        assertThat(item.stopId).isEqualTo(stop.id)
        val saved = env.savedOn(stop).single()
        assertThat(saved.id).isEqualTo(item.bookingId)
        assertThat(saved.status).isEqualTo(ReservationStatus.PENDING)
        assertThat(saved.holdExpiresAt).isNull()
        assertThat(item.holdExpiresAt).isNull()

        val history = env.historyOf(saved.id).single()
        assertThat(history.action).isEqualTo(BookingAction.REQUESTED)
        assertThat(history.fromStatus).isNull()
        assertThat(history.toStatus).isEqualTo(ReservationStatus.PENDING)
        assertThat(history.actorType).isEqualTo(BookingActorType.PARTNER)
        assertThat(history.actorId).isEqualTo(requester)
        assertThat(history.reason).isNull()
        assertThat(history.holdExpiresAt).isNull()
    }

    @Test
    fun `회사와 신청한 계정, 입력한 값, 정류장 이름과 번호가 저장되고 회원 상담 기록은 만들지 않는다`() {
        val stop = env.stop()
        val requester = UUID.randomUUID()

        val batch = env.apply(
            agency,
            stop,
            requesterId = requester,
            startDate = startDate,
            advertiserName = "테스트광고주",
            memo = "전면만",
            contractMonths = 12,
            contactName = "테스트 담당자",
            contactPhone = "02-000-0000",
            contactEmail = "partner@example.com",
        )

        val saved = env.savedOn(stop).single()
        assertThat(saved.channel).isEqualTo(BookingChannel.PARTNER)
        assertThat(saved.agencyId).isEqualTo(agency)
        assertThat(saved.memberId).isEqualTo(requester)
        assertThat(saved.bookingGroupId).isEqualTo(batch.bookingGroupId)
        assertThat(saved.desiredStartDate).isEqualTo(startDate)
        assertThat(saved.advertiserName).isEqualTo("테스트광고주")
        assertThat(saved.memo).isEqualTo("전면만")
        assertThat(saved.contractMonths).isEqualTo(12)
        assertThat(listOf(saved.contactName, saved.contactPhone, saved.contactEmail))
            .containsExactly("테스트 담당자", "02-000-0000", "partner@example.com")
        assertThat(saved.stopName).isEqualTo(stop.stopName)
        assertThat(saved.arsNo).isEqualTo(stop.arsNo)
        assertThat(env.consultationsOf(saved.id)).isEmpty()
    }

    @Test
    fun `신청 정보는 자기 회사와 관리자의 부킹 조회에 나온다`() {
        val stop = env.stop()
        val id = checkNotNull(
            env.apply(
                agency,
                stop,
                advertiserName = "조회병원",
                contractMonths = 6,
                contactName = "조회 담당자",
                contactPhone = "010-1111-2222",
                contactEmail = "view@example.com",
            ).items.single().bookingId,
        )

        val views = listOf(
            env.bookings.findDetail(agency, id).booking,
            env.bookings.findDetailForAdmin(id).booking,
            env.bookings.findPage(agency, null, null, 0, 100).items.single { it.bookingId == id },
            env.bookings.findByIds(listOf(id)).single(),
        )

        views.forEach { view ->
            assertThat(listOf(view.advertiserName, view.contractMonths, view.contactName, view.contactPhone, view.contactEmail))
                .containsExactly("조회병원", 6, "조회 담당자", "010-1111-2222", "view@example.com")
        }
        assertRejected(ReservationResult.BOOKING_NOT_FOUND) { env.bookings.findDetail(UUID.randomUUID(), id) }
    }

    @Test
    fun `메모는 비워 둘 수 있다`() {
        val stop = env.stop()

        env.applyOne(agency, stop).assertBooked()

        assertThat(env.savedOn(stop).single().memo).isNull()
    }

    /** 신청 칸 하나를 틀리게 넣는 경우 */
    enum class BadField(
        val apply: BookingTestEnv.(UUID, Array<StopInfo>) -> Unit,
    ) {
        BLANK_ADVERTISER({ agencyId, stops -> apply(agencyId, *stops, advertiserName = " ") }),
        LONG_ADVERTISER({ agencyId, stops -> apply(agencyId, *stops, advertiserName = "가".repeat(101)) }),
        ZERO_MONTHS({ agencyId, stops -> apply(agencyId, *stops, contractMonths = 0) }),
        MONTHS_61({ agencyId, stops -> apply(agencyId, *stops, contractMonths = 61) }),
        BLANK_CONTACT_NAME({ agencyId, stops -> apply(agencyId, *stops, contactName = "") }),
        LONG_CONTACT_NAME({ agencyId, stops -> apply(agencyId, *stops, contactName = "가".repeat(51)) }),
        PHONE_8({ agencyId, stops -> apply(agencyId, *stops, contactPhone = "01234567") }),
        PHONE_21({ agencyId, stops -> apply(agencyId, *stops, contactPhone = "0".repeat(21)) }),
        PHONE_HYPHENS_ONLY({ agencyId, stops -> apply(agencyId, *stops, contactPhone = "-".repeat(10)) }),
        PHONE_LETTERS({ agencyId, stops -> apply(agencyId, *stops, contactPhone = "010-1234-abcd") }),
        BLANK_PHONE({ agencyId, stops -> apply(agencyId, *stops, contactPhone = "") }),
        EMAIL_FORMAT({ agencyId, stops -> apply(agencyId, *stops, contactEmail = "not-an-email") }),
        LONG_EMAIL({ agencyId, stops -> apply(agencyId, *stops, contactEmail = emailOfLength(101)) }),
        BLANK_EMAIL({ agencyId, stops -> apply(agencyId, *stops, contactEmail = "") }),
        LONG_MEMO({ agencyId, stops -> apply(agencyId, *stops, memo = "가".repeat(501)) }),
    }

    @ParameterizedTest
    @EnumSource(BadField::class)
    fun `병원명 개월 수 담당자 연락처 메일이 빠지거나 틀리면 요청 전체를 거절하고 하나도 저장하지 않는다`(bad: BadField) {
        val stops = arrayOf(env.stop(), env.stop())

        assertRejected(CommonResult.VALIDATION_FAIL) { bad.apply(env, agency, stops) }

        assertThat(stops.flatMap { env.savedOn(it) }).isEmpty()
        assertThat(stops.map { env.redis.isHeld(it.id) }).containsOnly(false)
    }

    @Test
    fun `신청 칸의 경계값은 저장된다`() {
        val stops = List(4) { env.stop() }

        env.applyOne(agency, stops[0], contractMonths = 1).assertBooked()
        env.applyOne(agency, stops[1], contractMonths = 60).assertBooked()
        env.apply(
            agency,
            stops[2],
            advertiserName = "가".repeat(100),
            contactName = "가".repeat(50),
            contactPhone = "012345678",
            contactEmail = emailOfLength(100),
            memo = "가".repeat(500),
        ).items.single().assertBooked()
        env.apply(agency, stops[3], contactPhone = "0".repeat(20)).items.single().assertBooked()

        assertThat(stops.map { env.savedOn(it).single().contractMonths }).containsExactly(1, 60, 1, 1)
    }

    @Test
    fun `한 곳이 실패해도 나머지는 저장되고 결과는 요청 순서이며 저장된 것은 같은 묶음 번호를 갖는다`() {
        val first = env.stop()
        val held = env.stop().also { env.book(UUID.randomUUID(), it) }
        val unknown = env.stop().also { env.removeStop(it.id) }
        val ungraded = env.stop(bookable = false)
        val last = env.stop()
        env.redis.clear(held.id)

        val batch = env.apply(agency, first, held, unknown, ungraded, last)

        assertThat(batch.items.map { it.stopId }).containsExactly(first.id, held.id, unknown.id, ungraded.id, last.id)
        batch.items[0].assertBooked()
        batch.items[1].assertFailed(ReservationResult.STOP_ALREADY_BOOKED)
        batch.items[2].assertFailed(ReservationResult.STOP_NOT_FOUND)
        batch.items[3].assertFailed(ReservationResult.STOP_NOT_BOOKABLE)
        batch.items[4].assertBooked()
        val saved = listOf(first, last).map { env.savedOn(it).single() }
        assertThat(saved.map { it.bookingGroupId }).containsOnly(batch.bookingGroupId)
        assertThat(saved.flatMap { env.historyOf(it.id) }.map { it.action }).containsExactly(BookingAction.REQUESTED, BookingAction.REQUESTED)
        assertThat(env.savedOn(held)).hasSize(1)
        assertThat(env.savedOn(ungraded)).isEmpty()
    }

    @Test
    fun `신청할 때마다 묶음 번호가 새로 생긴다`() {
        val first = env.apply(agency, env.stop())
        val second = env.apply(agency, env.stop())

        assertThat(first.bookingGroupId).isNotEqualTo(second.bookingGroupId)
    }

    @Test
    fun `희망 시작일이 어제면 요청 전체를 거절하고 하나도 저장하지 않는다`() {
        val stops = listOf(env.stop(), env.stop())

        assertRejected(CommonResult.VALIDATION_FAIL) {
            env.apply(agency, *stops.toTypedArray(), startDate = today().minusDays(1))
        }

        assertThat(stops.flatMap { env.savedOn(it) }).isEmpty()
        assertThat(stops.map { env.redis.isHeld(it.id) }).containsOnly(false)
    }

    @Test
    fun `희망 시작일은 오늘부터 받는다`() {
        env.applyOne(agency, env.stop(), startDate = today()).assertBooked()
    }

    @Test
    fun `남이 잡은 정류장은 R0016이고 우리 회사 동료가 잡은 정류장은 R0003이다`() {
        val others = env.stop().also { env.book(UUID.randomUUID(), it) }
        val ours = env.stop().also { env.book(agency, it) }
        env.redis.mode = Mode.DOWN

        env.applyOne(agency, others).assertFailed(ReservationResult.STOP_ALREADY_BOOKED)
        env.applyOne(agency, ours).assertFailed(ReservationResult.RESERVATION_ALREADY_EXISTS)

        assertThat(env.savedOn(others) + env.savedOn(ours)).hasSize(2)
    }

    @ParameterizedTest
    @CsvSource(
        "-10, 0, ACTIVE, true",
        "-10, 1, ACTIVE, false",
        "0, 10, ACTIVE, false",
        "1, 10, ACTIVE, false",
        "0, 10, PENDING, false",
        "0, 10, CANCELLED, true",
        "0, 10, EXPIRED, true",
    )
    fun `신청 기간과 겹치는 점유 계약이 있으면 아직 시작하지 않았어도 R0016이다`(
        startOffset: Long,
        endOffset: Long,
        status: ContractStatus,
        bookable: Boolean,
    ) {
        val stop = env.stop()
        env.insertContract(stop, startDate.plusDays(startOffset).kst(), startDate.plusDays(endOffset).kst(), status)

        val item = env.applyOne(agency, stop, startDate = startDate)

        if (bookable) item.assertBooked() else item.assertFailed(ReservationResult.STOP_ALREADY_BOOKED)

        assertThat(env.savedOn(stop)).hasSize(if (bookable) 1 else 0)
    }

    /** 오늘 이후의 가장 가까운 1월 31일 */
    private fun nextJanuary31(): LocalDate =
        LocalDate.of(today().year, 1, 31).let { if (it.isBefore(today())) it.plusYears(1) else it }

    @ParameterizedTest
    @CsvSource("-1, false", "0, true")
    fun `1월 31일에 1개월이면 신청 기간은 2월 말일 0시까지이고 그 시각에 시작하는 계약은 막지 않는다`(offsetSeconds: Long, bookable: Boolean) {
        val januaryEnd = nextJanuary31()
        val februaryEnd = YearMonth.of(januaryEnd.year, 2).atEndOfMonth()
        val stop = env.stop()
        env.insertContract(stop, februaryEnd.kst().plusSeconds(offsetSeconds), februaryEnd.plusDays(30).kst())

        val state = env.bookings.findSlotStates(listOf(stop.id), januaryEnd, UUID.randomUUID(), 1)[stop.id]
        val item = env.applyOne(agency, stop, januaryEnd, contractMonths = 1)

        if (bookable) item.assertBooked() else item.assertFailed(ReservationResult.STOP_ALREADY_BOOKED)

        assertThat(state).isEqualTo(if (bookable) SlotState.Available else SlotState.Booked)
    }

    @Test
    fun `등급이 없으면 한도와 계약과 점유보다 먼저 R0015가 나온다`() {
        val company = UUID.randomUUID()
        repeat(2) { limited.book(company, limited.stop()) }
        val stop = limited.stop().also { limited.book(UUID.randomUUID(), it) }
        limited.insertContract(stop, startDate.kst(), startDate.plusDays(10).kst())
        limited.putStop(stop.copy(bookable = false))
        limited.redis.mode = Mode.DOWN

        limited.applyOne(company, stop, startDate).assertFailed(ReservationResult.STOP_NOT_BOOKABLE)
    }

    @Test
    fun `한도를 넘으면 계약과 우리 부킹보다 먼저 R0009가 나온다`() {
        val company = UUID.randomUUID()
        limited.book(company, limited.stop())
        val ours = limited.stop().also { limited.book(company, it) }
        val contracted = limited.stop()
        limited.insertContract(contracted, startDate.kst(), startDate.plusDays(10).kst())
        limited.redis.mode = Mode.DOWN

        limited.applyOne(company, ours, startDate).assertFailed(ReservationResult.RESERVATION_LIMIT_EXCEEDED)
        limited.applyOne(company, contracted, startDate).assertFailed(ReservationResult.RESERVATION_LIMIT_EXCEEDED)
    }

    @Test
    fun `계약이 있으면 우리 부킹보다 먼저 R0016이 나온다`() {
        val stop = env.stop().also { env.book(agency, it) }
        env.insertContract(stop, startDate.kst(), startDate.plusDays(10).kst())
        env.redis.mode = Mode.DOWN

        env.applyOne(agency, stop, startDate).assertFailed(ReservationResult.STOP_ALREADY_BOOKED)
    }

    @Test
    fun `한 번에 여러 곳을 신청해도 회사 한도까지만 잡힌다`() {
        val company = UUID.randomUUID()

        val batch = limited.apply(company, limited.stop(), limited.stop(), limited.stop())

        batch.items[0].assertBooked()
        batch.items[1].assertBooked()
        batch.items[2].assertFailed(ReservationResult.RESERVATION_LIMIT_EXCEEDED)
        assertThat(limited.savedBy(company)).hasSize(2)
        limited.applyOne(UUID.randomUUID(), limited.stop()).assertBooked()
    }

    @Test
    fun `확정된 부킹도 한도에 세고 만료 시각이 지난 부킹은 세지 않는다`() {
        val company = UUID.randomUUID()
        val approved = limited.bookApproved(company, limited.stop())
        limited.book(company, limited.stop())
        limited.applyOne(company, limited.stop()).assertFailed(ReservationResult.RESERVATION_LIMIT_EXCEEDED)

        limited.passHold(approved)

        limited.applyOne(company, limited.stop()).assertBooked()
        limited.applyOne(company, limited.stop()).assertFailed(ReservationResult.RESERVATION_LIMIT_EXCEEDED)
    }

    @ParameterizedTest
    @EnumSource(Mode::class, names = ["NORMAL", "DOWN"])
    fun `회원과 파트너는 서로 잡은 정류장을 잡지 못한다`(mode: Mode) {
        env.redis.mode = mode
        val byMember = env.stop().also { env.reserved(UUID.randomUUID(), it) }
        val consulting = env.stop()
        env.reservations.updateReservationStatus(env.reserved(UUID.randomUUID(), consulting), ReservationStatus.CONSULTING, null)
        val byPartner = env.stop().also { env.book(agency, it) }

        env.applyOne(agency, byMember).assertFailed(ReservationResult.STOP_ALREADY_BOOKED)
        env.applyOne(agency, consulting).assertFailed(ReservationResult.STOP_ALREADY_BOOKED)
        assertThat(env.reserve(UUID.randomUUID(), byPartner).errorCode).isEqualTo(ReservationResult.STOP_ALREADY_HELD.code)

        assertThat(listOf(byMember, consulting, byPartner).flatMap { env.savedOn(it) }).hasSize(3)
    }

    @ParameterizedTest
    @EnumSource(Mode::class, names = ["NORMAL", "DOWN"])
    fun `확정된 정류장은 회원도 다른 회사도 우리 회사도 다시 잡지 못한다`(mode: Mode) {
        env.redis.mode = mode
        val stop = env.stop()
        val bookingId = env.bookApproved(agency, stop)

        assertThat(env.reserve(UUID.randomUUID(), stop).errorCode).isEqualTo(ReservationResult.STOP_ALREADY_HELD.code)
        env.applyOne(UUID.randomUUID(), stop).assertFailed(ReservationResult.STOP_ALREADY_BOOKED)
        env.applyOne(agency, stop).assertFailed(ReservationResult.RESERVATION_ALREADY_EXISTS)

        assertThat(env.savedOn(stop).map { it.id to it.status }).containsExactly(bookingId to ReservationStatus.APPROVED)
    }

    @Test
    fun `Redis 잠금을 못 잡았고 부킹이 있으면 누구 것인지에 맞는 코드로 끝난다`() {
        val others = env.stop().also { env.book(UUID.randomUUID(), it) }
        val members = env.stop().also { env.reserved(UUID.randomUUID(), it) }
        val ours = env.stop().also { env.book(agency, it) }
        env.redis.mode = Mode.BLOCKED

        env.applyOne(agency, others).assertFailed(ReservationResult.STOP_ALREADY_BOOKED)
        env.applyOne(agency, members).assertFailed(ReservationResult.STOP_ALREADY_BOOKED)
        env.applyOne(agency, ours).assertFailed(ReservationResult.RESERVATION_ALREADY_EXISTS)
    }

    @Test
    fun `Redis 잠금을 한 번 못 잡았고 부킹이 없으면 다시 시도해 잠금을 얻고 잡는다`() {
        val stop = env.stop()
        env.redis.blockNext(1)

        env.applyOne(agency, stop).assertBooked()

        assertThat(env.redis.acquiredCount(stop.id)).isEqualTo(1)
        assertThat(env.savedOn(stop)).hasSize(1)
    }

    @Test
    fun `Redis 잠금을 끝까지 못 잡아도 빈 정류장이면 DB로 들어가 한 건만 잡힌다`() {
        val stop = env.stop()
        env.redis.mode = Mode.BLOCKED

        env.applyOne(agency, stop).assertBooked()
        env.applyOne(UUID.randomUUID(), stop).assertFailed(ReservationResult.STOP_ALREADY_BOOKED)

        assertThat(env.savedOn(stop).single().agencyId).isEqualTo(agency)
    }

    @Test
    fun `Redis 잠금을 끝까지 못 잡으면 DB에서 확인한 이유로 실패한다`() {
        val contracted = env.stop()
        env.insertContract(contracted, startDate.kst(), startDate.plusDays(10).kst())
        val ungraded = env.stop(bookable = false)
        env.redis.mode = Mode.BLOCKED

        env.applyOne(agency, contracted, startDate).assertFailed(ReservationResult.STOP_ALREADY_BOOKED)
        env.applyOne(agency, ungraded).assertFailed(ReservationResult.STOP_NOT_BOOKABLE)

        assertThat(env.savedOn(contracted) + env.savedOn(ungraded)).isEmpty()
    }

    @Test
    fun `Redis 잠금을 못 잡았어도 만료 시각이 지난 부킹은 없는 것으로 보고 넘겨받는다`() {
        val stop = env.stop()
        val overdue = env.book(UUID.randomUUID(), stop).also { env.passHold(it) }
        env.redis.mode = Mode.BLOCKED

        val item = env.applyOne(agency, stop)

        item.assertBooked()
        assertThat(env.savedOn(stop).associate { it.id to it.status })
            .isEqualTo(mapOf(overdue to ReservationStatus.EXPIRED, item.bookingId to ReservationStatus.PENDING))
    }

    @Test
    fun `Redis가 장애여도 한 건만 잡힌다`() {
        val stop = env.stop()
        env.redis.mode = Mode.DOWN

        env.applyOne(agency, stop).assertBooked()
        env.applyOne(UUID.randomUUID(), stop).assertFailed(ReservationResult.STOP_ALREADY_BOOKED)

        assertThat(env.savedOn(stop).single().agencyId).isEqualTo(agency)
    }

    /** 잡혀 있던 부킹이 풀리는 길 */
    enum class Release(
        val run: BookingTestEnv.(UUID, UUID) -> Unit,
    ) {
        CANCELLED({ agencyId, id -> bookings.cancel(agencyId, UUID.randomUUID(), id) }),
        REJECTED({ _, id -> bookings.reject(UUID.randomUUID(), id, "반려") }),
        APPROVAL_CANCELLED({ _, id ->
            approveAll(id)
            bookings.cancelApproval(UUID.randomUUID(), id, "가부킹 취소")
        }),
        EXPIRED({ _, id ->
            passHold(id)
            reservations.expireOverdueHolds()
        }),
    }

    @ParameterizedTest
    @EnumSource(Release::class)
    fun `부킹이 풀리면 Redis에 점유가 남지 않아 회원도 파트너도 바로 잡는다`(release: Release) {
        val forMember = env.stop()
        val forPartner = env.stop()
        listOf(forMember, forPartner).forEach { stop -> release.run(env, agency, env.book(agency, stop)) }

        assertThat(listOf(forMember, forPartner).map { env.redis.isHeld(it.id) }).containsOnly(false)
        assertThat(env.reserve(UUID.randomUUID(), forMember).errorCode).isNull()
        env.applyOne(agency, forPartner).assertBooked()
    }

    @Test
    fun `잡지 못한 신청은 Redis에 점유를 남기지 않아 다른 사람이 바로 잡는다`() {
        val company = UUID.randomUUID()
        repeat(2) { limited.book(company, limited.stop()) }
        val overLimit = limited.stop()
        val contracted = limited.stop()
        limited.insertContract(contracted, startDate.kst(), startDate.plusDays(10).kst())

        limited.applyOne(company, overLimit).assertFailed(ReservationResult.RESERVATION_LIMIT_EXCEEDED)
        limited.applyOne(UUID.randomUUID(), contracted, startDate).assertFailed(ReservationResult.STOP_ALREADY_BOOKED)

        assertThat(limited.reserve(UUID.randomUUID(), overLimit).errorCode).isNull()
        assertThat(limited.reserve(UUID.randomUUID(), contracted, startDate.plusDays(10)).errorCode).isNull()
    }
}

/** 메일 형식에 맞는 [length]자 주소 */
private fun emailOfLength(length: Int): String = "a@" + "b".repeat(63) + "." + "c".repeat(length - 70) + ".com"
