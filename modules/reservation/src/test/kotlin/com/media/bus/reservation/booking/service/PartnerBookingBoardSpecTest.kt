package com.media.bus.reservation.booking.service

import com.media.bus.reservation.booking.dto.BookingBoardRow
import com.media.bus.reservation.booking.dto.BookingBoardStatus
import com.media.bus.reservation.contract.entity.ContractTable
import com.media.bus.reservation.contract.entity.enums.ContractStatus
import com.media.bus.reservation.reservation.dto.response.StopInfo
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.support.*
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.jupiter.api.*
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

/** 현황판의 상태와 광고 종료일, 판매된 계약 줄. 여러 테스트가 같은 DB를 쓰므로 이름에 임의의 글자를 넣어 찾는다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(60)
@DisplayName("파트너 부킹 현황판의 상태와 계약")
class PartnerBookingBoardSpecTest {

    private val env = BookingTestEnv.h2()

    private val admin = UUID.randomUUID()
    private val agency = UUID.randomUUID()
    private val startDate = today().plusDays(30)
    private val baseTime = OffsetDateTime.now(KST).minusDays(1).withNano(0)

    private val tag = "현황${UUID.randomUUID().toString().take(8)}"
    private var sequence = 0

    @AfterAll
    fun tearDown() = env.close()

    private fun newTag(): String = "$tag-${++sequence}가"

    private fun row(
        stop: StopInfo,
        status: BookingBoardStatus,
        adEndDate: LocalDate? = null,
        ours: Boolean = false,
    ) = BookingBoardRow(stop.id, stop.arsNo, stop.stopName, ours, status, adEndDate)

    private fun contracted(stop: StopInfo, adEndDate: LocalDate) = row(stop, BookingBoardStatus.CONTRACTED, adEndDate)

    private fun board(keyword: String?, agencyId: UUID = agency): List<BookingBoardRow> {
        val page = env.bookings.findBoard(keyword, agencyId, 0, 100)
        assertThat(page.totalCnt).isEqualTo(page.items.size.toLong())

        return page.items
    }

    /** 어제부터 [lastDate]까지인 계약을 넣는다 */
    private fun contract(
        stop: StopInfo,
        lastDate: LocalDate = startDate,
        status: ContractStatus = ContractStatus.ACTIVE,
    ): UUID = env.insertContract(stop, today().minusDays(1).kst(), lastDate.plusDays(1).kst(), status)

    /** 부킹의 생성 시각을 기준 시각에서 [minutes]분 전으로 바꾼다 */
    private fun bookingCreatedAgo(id: UUID, minutes: Long) {
        assertThat(env.setCreatedAt(id, baseTime.minusMinutes(minutes))).isEqualTo(1)
    }

    /** 계약의 생성 시각을 기준 시각에서 [minutes]분 전으로 바꾼다 */
    private fun contractCreatedAgo(id: UUID, minutes: Long) {
        val updated = env.tx { ContractTable.update({ ContractTable.id eq id }) { it[createdAt] = baseTime.minusMinutes(minutes) } }
        assertThat(updated).isEqualTo(1)
    }

    @Test
    fun `부킹의 상태가 그대로 나오고 회원 예약은 상담 중이어도 PENDING이며 확정만 광고 종료일이 있다`() {
        val keyword = newTag()
        val pending = env.stop("$keyword 신청")
        val approved = env.stop("$keyword 완료")
        val confirmed = env.stop("$keyword 확정")
        val byMember = env.stop("$keyword 회원")
        val consulting = env.stop("$keyword 상담")
        val adEndDate = startDate.plusDays(44)
        env.book(agency, pending)
        env.bookApproved(agency, approved)
        env.confirmAll(env.bookApproved(agency, confirmed), end = adEndDate)
        env.reserved(UUID.randomUUID(), byMember)
        env.reservations.updateReservationStatus(env.reserved(UUID.randomUUID(), consulting), ReservationStatus.CONSULTING, null)

        assertThat(board(keyword)).containsExactlyInAnyOrder(
            row(pending, BookingBoardStatus.PENDING, ours = true),
            row(approved, BookingBoardStatus.APPROVED, ours = true),
            row(confirmed, BookingBoardStatus.CONFIRMED, adEndDate, ours = true),
            row(byMember, BookingBoardStatus.PENDING),
            row(consulting, BookingBoardStatus.PENDING),
        )
    }

    @Test
    fun `다른 회사의 부킹도 상태와 확정의 광고 종료일이 똑같이 나온다`() {
        val keyword = newTag()
        val pending = env.stop("$keyword 신청")
        val approved = env.stop("$keyword 완료")
        val first = env.stop("$keyword 확정 하나")
        val second = env.stop("$keyword 확정 둘")
        env.book(UUID.randomUUID(), pending)
        env.bookApproved(UUID.randomUUID(), approved)
        env.confirmAll(env.bookApproved(UUID.randomUUID(), first), end = startDate.plusDays(10))
        env.confirmAll(env.bookApproved(UUID.randomUUID(), second), end = startDate.plusDays(20))

        assertThat(board(keyword)).containsExactlyInAnyOrder(
            row(pending, BookingBoardStatus.PENDING),
            row(approved, BookingBoardStatus.APPROVED),
            row(first, BookingBoardStatus.CONFIRMED, startDate.plusDays(10)),
            row(second, BookingBoardStatus.CONFIRMED, startDate.plusDays(20)),
        )
    }

    @Test
    fun `확정 정보를 고치면 지금 확정 그룹의 종료일이 나오고 되돌리면 종료일이 없는 가부킹 완료다`() {
        val keyword = newTag()
        val stop = env.stop("$keyword 정류장")
        val id = env.bookApproved(agency, stop)
        val targetId = env.contractTarget()
        env.confirmAll(id, start = startDate, end = startDate.plusDays(10), targetId = targetId)
        val confirmed = board(keyword)

        env.bookings.updateConfirm(admin, updateOf(id, start = startDate, end = startDate.plusDays(50), targetId = targetId)).updated()
        val updated = board(keyword)
        env.bookings.revertConfirm(admin, id, "되돌림")

        assertThat(confirmed).containsExactly(row(stop, BookingBoardStatus.CONFIRMED, startDate.plusDays(10), ours = true))
        assertThat(updated).containsExactly(row(stop, BookingBoardStatus.CONFIRMED, startDate.plusDays(50), ours = true))
        assertThat(board(keyword)).containsExactly(row(stop, BookingBoardStatus.APPROVED, ours = true))
    }

    @Test
    fun `끝나지 않은 점유 계약은 시작 전이어도 누구에게나 우리 것이 아닌 CONTRACTED로 나온다`() {
        val keyword = newTag()
        val active = env.stop("$keyword 진행")
        val waiting = env.stop("$keyword 대기")
        val future = env.stop("$keyword 시작 전")
        val twice = env.stop("$keyword 이어진 계약")
        env.insertContractRow(active, today().minusDays(10).kst(), startDate.plusDays(1).kst(), memberId = agency)
        contract(waiting, status = ContractStatus.PENDING)
        env.insertContract(future, startDate.kst(), startDate.plusDays(11).kst())
        contract(twice)
        env.insertContract(twice, startDate.plusDays(1).kst(), startDate.plusDays(21).kst(), ContractStatus.PENDING)

        val rows = board(keyword)

        assertThat(rows).containsExactlyInAnyOrder(
            contracted(active, startDate),
            contracted(waiting, startDate),
            contracted(future, startDate.plusDays(10)),
            contracted(twice, startDate),
            contracted(twice, startDate.plusDays(20)),
        )
        assertThat(board(keyword, UUID.randomUUID())).isEqualTo(rows)
    }

    @Test
    fun `만료되거나 취소된 계약과 종료 일시가 지난 계약은 나오지 않는다`() {
        val keyword = newTag()
        val now = OffsetDateTime.now(KST)
        val start = now.minusDays(30)
        val soonEnd = now.plusHours(1)
        val expired = env.stop("$keyword 만료")
        val cancelled = env.stop("$keyword 취소")
        val overdueActive = env.stop("$keyword 지난 활성")
        val overdueWaiting = env.stop("$keyword 지난 대기")
        val ending = env.stop("$keyword 곧 끝남")
        contract(expired, status = ContractStatus.EXPIRED)
        contract(cancelled, status = ContractStatus.CANCELLED)
        env.insertContract(overdueActive, start, now.minusMinutes(1))
        env.insertContract(overdueWaiting, start, now.minusMinutes(1), ContractStatus.PENDING)
        env.insertContract(ending, start, soonEnd)

        assertThat(board(keyword)).containsExactly(contracted(ending, soonEnd.minusSeconds(1).toLocalDate()))
    }

    @Test
    fun `계약의 광고 종료일은 종료 일시 1초 전의 한국 날짜다`() {
        val keyword = newTag()
        val nextDay = startDate.plusDays(1).kst()
        val midnight = env.stop("$keyword 다음 날 0시")
        val lastSecond = env.stop("$keyword 23시 59분 59초")
        val afterMidnight = env.stop("$keyword 다음 날 0시 1초")
        env.insertContract(midnight, today().kst(), nextDay)
        env.insertContract(lastSecond, today().kst(), nextDay.minusSeconds(1))
        env.insertContract(afterMidnight, today().kst(), nextDay.plusSeconds(1))

        assertThat(board(keyword)).containsExactlyInAnyOrder(
            contracted(midnight, startDate),
            contracted(lastSecond, startDate),
            contracted(afterMidnight, startDate.plusDays(1)),
        )
    }

    @Test
    fun `계약 줄은 정류장 이름의 일부와 완전히 같은 정류장 번호로 찾고 맞지 않는 계약은 나오지 않는다`() {
        val keyword = newTag()
        val number = "번호${UUID.randomUUID().toString().take(8)}"
        val target = env.stop("앞 $keyword 뒤").copy(arsNo = number).also(env::putStop)
        val other = env.stop("${newTag()} 정류장")
        listOf(target, other).forEach { contract(it) }

        assertThat(board(keyword)).containsExactly(contracted(target, startDate))
        assertThat(board(number)).containsExactly(contracted(target, startDate))
        assertThat(board(number.dropLast(1))).isEmpty()
        assertThat(board("$keyword 없는 이름")).isEmpty()
        assertThat(board(null)).contains(contracted(target, startDate), contracted(other, startDate))
    }

    @Test
    fun `검색어의 퍼센트와 밑줄은 부킹과 계약 모두에서 글자 그대로 본다`() {
        val keyword = newTag()
        val names = listOf("$keyword%끝", "${keyword}_끝", "${keyword}중끝")
        val booked = names.map { env.stop(it) }
        val sold = names.map { env.stop(it) }
        booked.forEach { env.book(agency, it) }
        sold.forEach { contract(it) }

        assertThat(board(names[0])).containsExactlyInAnyOrder(
            row(booked[0], BookingBoardStatus.PENDING, ours = true),
            contracted(sold[0], startDate),
        )
        assertThat(board(names[1])).containsExactlyInAnyOrder(
            row(booked[1], BookingBoardStatus.PENDING, ours = true),
            contracted(sold[1], startDate),
        )
    }

    @Test
    fun `부킹과 계약은 생성 시각 최신순으로 섞이고 한 정류장에 둘 다 있으면 두 줄이다`() {
        val keyword = newTag()
        val both = env.stop("$keyword 둘 다")
        val booked = env.stop("$keyword 부킹")
        val sold = env.stop("$keyword 계약")
        bookingCreatedAgo(env.book(agency, both), 10)
        contractCreatedAgo(contract(sold), 20)
        bookingCreatedAgo(env.bookApproved(UUID.randomUUID(), booked), 30)
        contractCreatedAgo(contract(both), 40)

        assertThat(board(keyword)).containsExactly(
            row(both, BookingBoardStatus.PENDING, ours = true),
            contracted(sold, startDate),
            row(booked, BookingBoardStatus.APPROVED),
            contracted(both, startDate),
        )
    }

    @Test
    fun `페이지가 부킹과 계약에 걸쳐도 빠지거나 겹치는 줄이 없고 전체 건수는 둘의 합이다`() {
        val keyword = newTag()
        val expected = (0L until 7L).map { index ->
            val stop = env.stop("$keyword $index")

            if (index % 3 == 0L) {
                contractCreatedAgo(contract(stop), index)
                contracted(stop, startDate)
            } else {
                bookingCreatedAgo(env.book(agency, stop), index)
                row(stop, BookingBoardStatus.PENDING, ours = true)
            }
        }

        val pages = (0..4).map { env.bookings.findBoard(keyword, agency, it, 2) }

        assertThat(pages.map { it.items }).isEqualTo(expected.chunked(2) + listOf(emptyList()))
        assertThat(pages.map { it.totalCnt }).containsOnly(7L)
        assertThat(pages.map { it.pageNum }).containsExactly(0, 1, 2, 3, 4)
        assertThat(pages.map { it.pageRows }).containsOnly(2)
    }

    @Test
    fun `생성 시각이 모두 같아도 페이지를 이어 붙이면 모든 줄이 한 번씩 나온다`() {
        val keyword = newTag()
        val booked = List(4) { env.stop("$keyword 부킹 $it") }
        val sold = List(4) { env.stop("$keyword 계약 $it") }
        booked.forEach { bookingCreatedAgo(env.book(agency, it), 5) }
        sold.forEach { contractCreatedAgo(contract(it), 5) }

        val paged = (0..2).flatMap { env.bookings.findBoard(keyword, agency, it, 3).items }

        assertThat(paged).containsExactlyInAnyOrderElementsOf(
            booked.map { row(it, BookingBoardStatus.PENDING, ours = true) } + sold.map { contracted(it, startDate) },
        )
    }
}
