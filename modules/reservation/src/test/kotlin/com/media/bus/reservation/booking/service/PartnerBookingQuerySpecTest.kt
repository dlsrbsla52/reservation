package com.media.bus.reservation.booking.service

import com.media.bus.reservation.booking.dto.BookingBoardRow
import com.media.bus.reservation.booking.dto.BookingBoardStatus
import com.media.bus.reservation.booking.dto.PartnerBookingSearchCondition
import com.media.bus.reservation.booking.dto.PartnerBookingView
import com.media.bus.reservation.booking.dto.SlotState
import com.media.bus.reservation.booking.entity.enums.BookingAction
import com.media.bus.reservation.booking.entity.enums.BookingActorType
import com.media.bus.reservation.reservation.dto.response.StopInfo
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.reservation.hold.HoldProperties
import com.media.bus.reservation.reservation.result.ReservationResult
import com.media.bus.reservation.support.*
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.*
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

/** 정류장 상태, 현황판, 내 부킹, 부킹 관리 조회. 여러 테스트가 같은 DB를 쓰므로 이름에 임의의 글자를 넣어 찾는다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(60)
@DisplayName("파트너 부킹 조회")
class PartnerBookingQuerySpecTest {

    private val env = BookingTestEnv.h2()

    private val admin = UUID.randomUUID()
    private val startDate = today().plusDays(30)

    private val tag = "검색${UUID.randomUUID().toString().take(8)}"
    private var sequence = 0

    @AfterAll
    fun tearDown() = env.close()

    private fun newTag(): String = "$tag-${++sequence}가"

    private fun row(
        stop: StopInfo,
        ours: Boolean,
        status: BookingBoardStatus = BookingBoardStatus.PENDING,
    ) = BookingBoardRow(stop.id, stop.arsNo, stop.stopName, ours, status, null)

    private fun board(keyword: String?, agencyId: UUID = UUID.randomUUID()): List<BookingBoardRow> =
        env.bookings.findBoard(keyword, agencyId, 0, 100).items

    private fun condition(
        status: ReservationStatus? = null,
        agencyId: UUID? = null,
        bookingGroupId: UUID? = null,
        keyword: String? = null,
        createdFrom: LocalDate? = null,
        createdTo: LocalDate? = null,
    ) = PartnerBookingSearchCondition(status, agencyId, bookingGroupId, keyword, createdFrom, createdTo, null, false)

    private fun searchIds(condition: PartnerBookingSearchCondition): List<UUID> {
        val page = env.bookings.searchForAdmin(condition, 0, 100)
        assertThat(page.totalCnt).isEqualTo(page.items.size.toLong())

        return page.items.map { it.bookingId }
    }

    /** 신청한 시각을 [minutes]분 전으로 바꾼다 */
    private fun UUID.requestedMinutesAgo(minutes: Long): UUID = also { env.setCreatedAt(it, OffsetDateTime.now(KST).minusMinutes(minutes)) }

    @Test
    fun `정류장마다 비었는지 남이 잡았는지 우리 부킹인지 돌려준다`() {
        val agency = UUID.randomUUID()
        val free = env.stop()
        val byPartner = env.stop().also { env.book(UUID.randomUUID(), it) }
        val byMember = env.stop().also { env.reserved(UUID.randomUUID(), it) }
        val approvedByOther = env.stop().also { env.bookApproved(UUID.randomUUID(), it) }
        val contracted = env.stop().also { env.insertContract(it, startDate.kst(), startDate.plusDays(1).kst()) }
        val pending = env.stop()
        val approved = env.stop()
        val pendingId = env.book(agency, pending)
        val approvedId = env.bookApproved(agency, approved)
        val stops = listOf(free, byPartner, byMember, approvedByOther, contracted, pending, approved)

        val states = env.bookings.findSlotStates(stops.map { it.id }, startDate, agency)

        assertThat(states.keys).containsExactlyInAnyOrderElementsOf(stops.map { it.id })
        assertThat(states[free.id]).isEqualTo(SlotState.Available)
        assertThat(listOf(byPartner, byMember, approvedByOther, contracted).map { states[it.id] }).containsOnly(SlotState.Booked)
        assertOurs(states[pending.id], pendingId, ReservationStatus.PENDING)
        assertOurs(states[approved.id], approvedId, ReservationStatus.APPROVED)
    }

    private fun assertOurs(
        state: SlotState?,
        bookingId: UUID,
        status: ReservationStatus,
    ) {
        assertThat(state).isInstanceOf(SlotState.Ours::class.java)
        val ours = state as SlotState.Ours
        assertThat(ours.bookingId).isEqualTo(bookingId)
        assertThat(ours.status).isEqualTo(status)
        assertThat(ours.holdExpiresAt?.toInstant()).isEqualTo(env.saved(bookingId).holdExpiresAt?.toInstant())
    }

    @Test
    fun `희망 시작일 뒤에 끝나는 계약은 아직 시작하지 않았어도 남이 잡은 것으로 본다`() {
        val stop = env.stop()
        env.insertContract(stop, startDate.kst(), startDate.plusDays(10).kst())

        val states = listOf(-1L, 0L, 9L, 10L).map { offset ->
            env.bookings.findSlotStates(listOf(stop.id), startDate.plusDays(offset), UUID.randomUUID())[stop.id]
        }

        assertThat(states).containsExactly(SlotState.Booked, SlotState.Booked, SlotState.Booked, SlotState.Available)
    }

    @Test
    fun `우리 부킹이 있으면 계약이 있어도 우리 부킹으로 나온다`() {
        val agency = UUID.randomUUID()
        val stop = env.stop()
        val bookingId = env.book(agency, stop)
        env.insertContract(stop, startDate.kst(), startDate.plusDays(10).kst())

        assertOurs(env.bookings.findSlotStates(listOf(stop.id), startDate, agency)[stop.id], bookingId, ReservationStatus.PENDING)
    }

    @Test
    fun `만료 시각이 지났거나 끝난 부킹의 정류장은 비어 있는 것으로 본다`() {
        val agency = UUID.randomUUID()
        val ours = env.stop().also { stop -> env.passHold(env.book(agency, stop)) }
        val others = env.stop().also { stop -> env.passHold(env.bookApproved(UUID.randomUUID(), stop)) }
        val members = env.stop().also { stop -> env.passHold(env.reserved(UUID.randomUUID(), stop)) }
        val rejected = env.stop().also { stop -> env.bookings.reject(admin, env.book(agency, stop), "반려") }

        val states = env.bookings.findSlotStates(listOf(ours, others, members, rejected).map { it.id }, startDate, agency)

        assertThat(states).hasSize(4)
        assertThat(states.values).containsOnly(SlotState.Available)
    }

    @Test
    fun `현황판에는 지금 잡혀 있는 회원 예약과 파트너 부킹이 최신순으로 나온다`() {
        val agency = UUID.randomUUID()
        val keyword = newTag()
        val byMember = env.stop("$keyword 회원")
        val byOther = env.stop("$keyword 다른 회사")
        val ours = env.stop("$keyword 우리")
        val approved = env.stop("$keyword 확정")
        env.reserved(UUID.randomUUID(), byMember).requestedMinutesAgo(30)
        env.book(UUID.randomUUID(), byOther).requestedMinutesAgo(10)
        env.book(agency, ours).requestedMinutesAgo(40)
        env.bookApproved(UUID.randomUUID(), approved).requestedMinutesAgo(20)

        val page = env.bookings.findBoard(keyword, agency, 0, 20)

        assertThat(page.items).containsExactly(
            row(byOther, false),
            row(approved, false, BookingBoardStatus.APPROVED),
            row(byMember, false),
            row(ours, true),
        )
        assertThat(page.totalCnt).isEqualTo(4)
    }

    @Test
    fun `현황판의 한 줄에는 정류장과 우리 회사 것인지와 상태와 광고 종료일만 있고 남의 부킹 정보는 없다`() {
        val other = UUID.randomUUID()
        val requester = UUID.randomUUID()
        val keyword = newTag()
        val stop = env.stop("$keyword 정류장")
        val batch = env.apply(other, stop, requesterId = requester, advertiserName = "비밀광고주", memo = "비밀메모")

        val row = board(keyword).single()

        assertThat(BookingBoardRow::class.java.declaredFields.filterNot { it.isSynthetic }.map { it.name })
            .containsExactlyInAnyOrder("stopId", "arsNo", "stopName", "ours", "status", "adEndDate")
        assertThat(row).isEqualTo(row(stop, false))
        assertThat(row.toString()).doesNotContain(
            other.toString(),
            requester.toString(),
            batch.bookingGroupId.toString(),
            batch.items.single().bookingId.toString(),
            startDate.toString(),
            "비밀",
        )
    }

    @Test
    fun `현황판은 정류장 이름의 일부와 정류장 번호로 찾는다`() {
        val keyword = newTag()
        val target = env.stop("앞 $keyword 뒤")
        val other = env.stop("${newTag()} 정류장")
        listOf(target, other).forEach { env.book(UUID.randomUUID(), it) }

        assertThat(board(keyword)).containsExactly(row(target, false))
        assertThat(board(target.arsNo)).containsExactly(row(target, false))
    }

    @Test
    fun `만료와 반려와 취소된 부킹은 현황판에 없다`() {
        val agency = UUID.randomUUID()
        val keyword = newTag()
        val stops = List(5) { env.stop("$keyword $it") }
        val ids = stops.map { env.book(agency, it) }
        env.bookings.reject(admin, ids[0], "반려")
        env.bookings.cancel(agency, UUID.randomUUID(), ids[1])
        env.passHold(ids[2])
        env.reservations.expireOverdueHolds()
        env.passHold(ids[3])

        val page = env.bookings.findBoard(keyword, agency, 0, 20)

        assertThat(page.items).containsExactly(row(stops[4], true))
        assertThat(page.totalCnt).isEqualTo(1)
    }

    @Test
    fun `현황판은 페이지로 나뉘고 전체 건수를 함께 준다`() {
        val keyword = newTag()
        val stops = List(3) { env.stop("$keyword $it") }
        stops.forEachIndexed { index, stop -> env.book(UUID.randomUUID(), stop).requestedMinutesAgo(10L + index) }

        val second = env.bookings.findBoard(keyword, UUID.randomUUID(), 1, 2)

        assertThat(second.items).containsExactly(row(stops[2], false))
        assertThat(second.totalCnt).isEqualTo(3)
        assertThat(second.pageRows to second.pageNum).isEqualTo(2 to 1)
    }

    @Test
    fun `정류장 이름이 저장되지 않은 옛 예약도 현황판에 정류장 이름과 번호가 나온다`() {
        val known = env.stop()
        val unknown = env.stop().also { env.removeStop(it.id) }
        listOf(known, unknown).forEach { env.insertOldReservation(it) }

        val rows = board(null).associateBy { it.stopId }

        assertThat(rows[known.id]).isEqualTo(row(known, false))
        assertThat(rows[unknown.id]).isEqualTo(BookingBoardRow(unknown.id, null, "", false, BookingBoardStatus.PENDING, null))
    }

    @Test
    fun `내 부킹에는 우리 회사 것만 동료 것까지 최신순으로 나온다`() {
        val agency = UUID.randomUUID()
        val requester = UUID.randomUUID()
        val stop = env.stop()
        val batch = env.apply(agency, stop, requesterId = requester, startDate = startDate, advertiserName = "테스트광고주", memo = "메모")
        val mine = checkNotNull(batch.items.single().bookingId).requestedMinutesAgo(10)
        val colleagues = env.book(agency, env.stop()).requestedMinutesAgo(5)
        env.book(UUID.randomUUID(), env.stop())
        env.reserved(requester, env.stop())

        val page = env.bookings.findPage(agency, null, null, 0, 20)

        assertThat(page.items.map { it.bookingId }).containsExactly(colleagues, mine)
        assertThat(page.totalCnt).isEqualTo(2)
        assertThat(env.bookings.findPage(agency, null, null, 1, 1).items.map { it.bookingId }).containsExactly(mine)
        assertView(page.items.last(), batch.bookingGroupId, agency, requester, stop)
    }

    private fun assertView(
        view: PartnerBookingView,
        groupId: UUID,
        agencyId: UUID,
        requesterId: UUID,
        stop: StopInfo,
    ) {
        assertThat(view.bookingGroupId).isEqualTo(groupId)
        assertThat(view.agencyId).isEqualTo(agencyId)
        assertThat(view.requesterId).isEqualTo(requesterId)
        assertThat(view.stopId).isEqualTo(stop.id)
        assertThat(view.arsNo).isEqualTo(stop.arsNo)
        assertThat(view.stopName).isEqualTo(stop.stopName)
        assertThat(view.status).isEqualTo(ReservationStatus.PENDING)
        assertThat(view.desiredStartDate).isEqualTo(startDate)
        assertThat(view.advertiserName).isEqualTo("테스트광고주")
        assertThat(view.memo).isEqualTo("메모")
        assertThat(view.holdExpiresAt?.toInstant()).isEqualTo(env.saved(view.bookingId).holdExpiresAt?.toInstant())
        assertThat(view.decisionReason).isNull()
    }

    @Test
    fun `내 부킹은 정류장 이름과 번호와 상태로 거른다`() {
        val agency = UUID.randomUUID()
        val keyword = newTag()
        val named = env.stop("$keyword 정류장")
        val other = env.stop()
        val approved = env.bookApproved(agency, named)
        val pending = env.book(agency, other)

        val find = { word: String?, status: ReservationStatus? ->
            env.bookings.findPage(agency, word, status, 0, 20).items.map { it.bookingId }
        }

        assertThat(find(keyword, null)).containsExactly(approved)
        assertThat(find(other.arsNo, null)).containsExactly(pending)
        assertThat(find(null, ReservationStatus.APPROVED)).containsExactly(approved)
        assertThat(find(keyword, ReservationStatus.PENDING)).isEmpty()
    }

    @Test
    fun `마지막 승인 반려 확정 취소의 사유가 결정 사유로 나온다`() {
        val agency = UUID.randomUUID()
        val id = env.book(agency, env.stop())
        val reason = { env.bookings.findPage(agency, null, null, 0, 20).items.single().decisionReason }

        env.approveAll(id, reason = "구역 확인함", adminId = admin)
        env.bookings.changeHold(admin, id, OffsetDateTime.now(KST).plusDays(20))
        val afterExtend = reason()
        env.bookings.cancelApproval(admin, id, "입금 안 됨")

        assertThat(afterExtend).isEqualTo("구역 확인함")
        assertThat(reason()).isEqualTo("입금 안 됨")
        assertThat(env.bookings.findDetail(agency, id).booking.decisionReason).isEqualTo("입금 안 됨")
        assertThat(env.bookings.findDetail(agency, id).booking.holdExpiresAt).isNull()
    }

    @Test
    fun `상세에는 이력이 오래된 것부터 사유와 처리한 쪽까지 나온다`() {
        val agency = UUID.randomUUID()
        val requester = UUID.randomUUID()
        val id = env.book(agency, env.stop(), requesterId = requester)
        env.approveAll(id, reason = "구역 확인함", adminId = admin)

        val histories = listOf(env.bookings.findDetail(agency, id), env.bookings.findDetailForAdmin(id)).map { it.history }

        histories.forEach { history ->
            assertThat(history.map { it.action }).containsExactly(BookingAction.REQUESTED, BookingAction.APPROVED)
            assertThat(history.map { it.fromStatus }).containsExactly(null, ReservationStatus.PENDING)
            assertThat(history.map { it.toStatus }).containsExactly(ReservationStatus.PENDING, ReservationStatus.APPROVED)
            assertThat(history.map { it.actorType }).containsExactly(BookingActorType.PARTNER, BookingActorType.ADMIN)
            assertThat(history.map { it.actorId }).containsExactly(requester, admin)
            assertThat(history.map { it.reason }).containsExactly(null, "구역 확인함")
        }
    }

    @Test
    fun `다른 회사 부킹과 회원 예약과 없는 번호의 상세는 R0017이다`() {
        val agency = UUID.randomUUID()
        val others = env.book(UUID.randomUUID(), env.stop())
        val members = env.reserved(UUID.randomUUID(), env.stop())

        listOf(others, members, UUID.randomUUID()).forEach {
            assertRejected(ReservationResult.BOOKING_NOT_FOUND) { env.bookings.findDetail(agency, it) }
        }
        listOf(members, UUID.randomUUID()).forEach {
            assertRejected(ReservationResult.BOOKING_NOT_FOUND) { env.bookings.findDetailForAdmin(it) }
        }
    }

    @Test
    fun `부킹 관리 검색은 모든 회사를 최신순으로 보고 회원 예약은 뺀다`() {
        val keyword = newTag()
        val older = env.book(UUID.randomUUID(), env.stop("$keyword 하나")).requestedMinutesAgo(10)
        val newer = env.book(UUID.randomUUID(), env.stop("$keyword 둘")).requestedMinutesAgo(5)
        env.reserved(UUID.randomUUID(), env.stop("$keyword 회원"))

        assertThat(searchIds(condition(keyword = keyword))).containsExactly(newer, older)
    }

    @Test
    fun `부킹 관리 검색은 상태와 회사와 묶음 번호와 정류장 번호로 거른다`() {
        val agency = UUID.randomUUID()
        val stops = List(2) { env.stop() }
        val batch = env.apply(agency, *stops.toTypedArray())
        val grouped = batch.items.mapNotNull { it.bookingId }
        val approved = env.bookApproved(agency, env.stop())

        assertThat(searchIds(condition(agencyId = agency))).containsExactlyInAnyOrder(approved, *grouped.toTypedArray())
        assertThat(searchIds(condition(agencyId = agency, status = ReservationStatus.APPROVED))).containsExactly(approved)
        assertThat(searchIds(condition(bookingGroupId = batch.bookingGroupId))).containsExactlyInAnyOrder(*grouped.toTypedArray())
        assertThat(searchIds(condition(keyword = stops[0].arsNo))).containsExactly(grouped[0])
    }

    @Test
    fun `부킹 관리 검색의 신청일은 한국 날짜이고 양 끝을 포함한다`() {
        val agency = UUID.randomUUID()
        val day = LocalDate.of(2026, 3, 10)
        val times = listOf(day.kst().minusSeconds(1), day.kst(), day.plusDays(1).kst().minusSeconds(1), day.plusDays(1).kst())
        val ids = times.map { time -> env.book(agency, env.stop()).also { env.setCreatedAt(it, time) } }

        assertThat(searchIds(condition(agencyId = agency, createdFrom = day, createdTo = day))).containsExactly(ids[2], ids[1])
        assertThat(searchIds(condition(agencyId = agency, createdFrom = day))).containsExactly(ids[3], ids[2], ids[1])
        assertThat(searchIds(condition(agencyId = agency, createdTo = day))).containsExactly(ids[2], ids[1], ids[0])
    }

    @Test
    fun `쓰는 수에는 승인 대기와 확정만 들어가고 만료 시각이 지났거나 끝난 것은 빠진다`() {
        val agency = UUID.randomUUID()
        env.book(agency, env.stop())
        env.bookApproved(agency, env.stop())
        env.passHold(env.book(agency, env.stop()))
        env.bookings.cancel(agency, UUID.randomUUID(), env.book(agency, env.stop()))
        env.book(UUID.randomUUID(), env.stop())

        val quota = env.bookings.findQuota(agency)

        assertThat(quota.used).isEqualTo(2)
        assertThat(quota.limit).isEqualTo(200)
    }

    @Test
    fun `한도는 설정한 값이다`() {
        BookingTestEnv.h2(HoldProperties(maxActivePerAgency = 3)).use { small ->
            assertThat(small.bookings.findQuota(UUID.randomUUID()).limit).isEqualTo(3)
        }
    }
}
