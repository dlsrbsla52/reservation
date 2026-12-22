package com.media.bus.reservation.booking.service

import com.media.bus.common.result.Result
import com.media.bus.common.result.type.CommonResult
import com.media.bus.reservation.booking.dto.ApprovalConflict
import com.media.bus.reservation.booking.dto.ApprovalResult
import com.media.bus.reservation.booking.dto.ApproveBookingsCommand
import com.media.bus.reservation.booking.dto.BookingApprovalView
import com.media.bus.reservation.booking.dto.PartnerBookingSearchCondition
import com.media.bus.reservation.booking.entity.enums.BookingAction
import com.media.bus.reservation.booking.entity.enums.BookingActorType
import com.media.bus.reservation.contract.entity.enums.ContractStatus
import com.media.bus.reservation.contracttarget.entity.enums.ContractTargetStatus
import com.media.bus.reservation.reservation.dto.response.StopInfo
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.reservation.result.ReservationResult
import com.media.bus.reservation.support.*
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.*
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource
import java.time.ZoneOffset
import java.util.*

/** 같은 회사 부킹의 전체 승인과 미리 확인. 하나라도 걸리면 아무것도 저장하지 않는다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(60)
@DisplayName("파트너 부킹 전체 승인")
class PartnerBookingApprovalSpecTest {

    private val env = BookingTestEnv.h2()

    private val admin = UUID.randomUUID()
    private val start = today().plusDays(30)
    private val end = start.plusDays(9)

    @AfterAll
    fun tearDown() = env.close()

    /** 회사의 정류장 [count]곳을 신청하고 정류장과 부킹 ID를 돌려준다 */
    private fun booked(company: UUID, count: Int): List<Pair<StopInfo, UUID>> = List(count) {
        val stop = env.stop()
        stop to env.book(company, stop)
    }

    private fun approve(vararg ids: UUID): ApprovalResult = env.bookings.approve(admin, env.approvalOf(*ids, start = start, end = end))

    private fun check(vararg ids: UUID): ApprovalResult = env.bookings.checkApproval(env.approvalOf(*ids, start = start, end = end))

    private fun condition(
        agencyId: UUID? = null,
        status: ReservationStatus? = null,
        approvalGroupId: UUID? = null,
        endedOnly: Boolean = false,
    ) = PartnerBookingSearchCondition(status, agencyId, null, null, null, null, approvalGroupId, endedOnly)

    private fun searchIds(condition: PartnerBookingSearchCondition): List<UUID> =
        env.bookings.searchForAdmin(condition, 0, 100).items.map { it.bookingId }

    @Test
    fun `3건을 승인하면 그룹 하나에 세 부킹이 들어가고 이력은 부킹마다 한 줄이다`() {
        val company = UUID.randomUUID()
        val ids = booked(company, 3).map { it.second }
        val target = env.contractTarget()

        val result = env.bookings.approve(
            admin,
            env.approvalOf(*ids.toTypedArray(), start = start, end = end, targetId = target, reason = "일괄 승인"),
        )

        val groupId = result.approvedGroupId()
        assertThat(env.groupsOf(company)).containsExactly(SavedApprovalGroup(groupId, company, target, start, end, admin, "일괄 승인", null))
        assertThat(ids.map { env.saved(it).status }).containsOnly(ReservationStatus.APPROVED)
        assertThat(ids.map { env.approvalGroupIdOf(it) }).containsOnly(groupId)
        ids.forEach { id ->
            val history = env.historyOf(id)
            assertThat(history.map { it.action }).containsExactly(BookingAction.REQUESTED, BookingAction.APPROVED)
            assertThat(history.last().fromStatus to history.last().toStatus).isEqualTo(ReservationStatus.PENDING to ReservationStatus.APPROVED)
            assertThat(history.last().actorType to history.last().actorId).isEqualTo(BookingActorType.ADMIN to admin)
            assertThat(history.last().reason).isEqualTo("일괄 승인")
        }
    }

    @Test
    fun `승인한 부킹의 조회에는 승인 정보가 나오고 가부킹 신청과 가부킹 취소에는 없다`() {
        val company = UUID.randomUUID()
        val (approved, pending) = booked(company, 2).map { it.second }
        val target = env.contractTarget()
        val groupId = env.approveAll(approved, start = start, end = end, targetId = target)
        val expected = BookingApprovalView(groupId, target, env.targetName(target), start, end)
        val shown = mapOf(approved to expected, pending to null)

        assertThat(env.bookings.findDetailForAdmin(approved).booking.approval).isEqualTo(expected)
        assertThat(env.bookings.findDetail(company, approved).booking.approval).isEqualTo(expected)
        assertThat(env.bookings.findPage(company, null, null, 0, 20).items.associate { it.bookingId to it.approval }).isEqualTo(shown)
        assertThat(env.bookings.searchForAdmin(condition(agencyId = company), 0, 20).items.associate { it.bookingId to it.approval })
            .isEqualTo(shown)
        assertThat(env.bookings.findByIds(listOf(approved, pending)).associate { it.bookingId to it.approval }).isEqualTo(shown)

        env.bookings.cancelApproval(admin, approved, "가부킹 취소")

        assertThat(env.bookings.findDetailForAdmin(approved).booking.approval).isNull()
        assertThat(env.approvalGroupIdOf(approved)).isEqualTo(groupId)
    }

    @Test
    fun `부킹 관리 검색은 승인 그룹으로 거른다`() {
        val company = UUID.randomUUID()
        val ids = booked(company, 3).map { it.second }
        val first = env.approveAll(ids[0], ids[1])
        val second = env.approveAll(ids[2])

        assertThat(searchIds(condition(approvalGroupId = first))).containsExactlyInAnyOrder(ids[0], ids[1])
        assertThat(searchIds(condition(approvalGroupId = second))).containsExactly(ids[2])
        assertThat(searchIds(condition(approvalGroupId = first, agencyId = UUID.randomUUID()))).isEmpty()
    }

    @Test
    fun `종료일 지남은 가부킹 완료 가운데 승인 종료일이 오늘보다 앞인 것만 고른다`() {
        val company = UUID.randomUUID()
        val (ended, endsToday, endsTomorrow, cancelled, pending) = booked(company, 5).map { it.second }
        val groups = listOf(ended, endsToday, endsTomorrow, cancelled).map { env.approveAll(it, start = today()) }
        listOf(today().minusDays(1), today(), today().plusDays(1), today().minusDays(1)).zip(groups).forEach { (endDate, groupId) ->
            env.setGroupPeriod(groupId, endDate.minusDays(10), endDate)
        }
        env.bookings.cancelApproval(admin, cancelled, "가부킹 취소")

        assertThat(searchIds(condition(agencyId = company, endedOnly = true))).containsExactly(ended)
        assertThat(searchIds(condition(agencyId = company, endedOnly = true, status = ReservationStatus.APPROVED))).containsExactly(ended)
        assertThat(searchIds(condition(agencyId = company, endedOnly = true, status = ReservationStatus.PENDING))).isEmpty()
        assertThat(searchIds(condition(agencyId = company)))
            .containsExactlyInAnyOrder(ended, endsToday, endsTomorrow, cancelled, pending)
    }

    /** 승인을 막는 부킹의 종류와 그 코드 */
    enum class Fault(
        val expected: ReservationResult,
    ) {
        NOT_FOUND(ReservationResult.BOOKING_NOT_FOUND),
        MEMBER_RESERVATION(ReservationResult.BOOKING_NOT_FOUND),
        REJECTED(ReservationResult.RESERVATION_INVALID_STATE_TRANSITION),
        APPROVED(ReservationResult.RESERVATION_INVALID_STATE_TRANSITION),
        CONTRACT_OVERLAP(ReservationResult.STOP_UNDER_CONTRACT),
    }

    private fun faulty(fault: Fault, company: UUID): UUID = when (fault) {
        Fault.NOT_FOUND -> UUID.randomUUID()
        Fault.MEMBER_RESERVATION -> env.reserved(UUID.randomUUID(), env.stop())
        Fault.REJECTED -> env.book(company, env.stop()).also { env.bookings.reject(admin, it, "반려") }
        Fault.APPROVED -> env.bookApproved(company, env.stop())
        Fault.CONTRACT_OVERLAP -> env.stop().let { stop ->
            env.book(company, stop).also { env.insertContract(stop, start.kst(), start.plusDays(1).kst()) }
        }
    }

    @ParameterizedTest
    @EnumSource(Fault::class)
    fun `3건 가운데 하나라도 걸리면 셋 다 그대로이고 그룹과 이력이 생기지 않는다`(fault: Fault) {
        val company = UUID.randomUUID()
        val first = env.book(company, env.stop())
        val bad = faulty(fault, company)
        val last = env.book(company, env.stop())
        val existing = if (fault == Fault.NOT_FOUND) listOf(first, last) else listOf(first, bad, last)
        val groupsBefore = env.groupsOf(company)

        val result = env.unchangedAfter(*existing.toTypedArray()) { approve(first, bad, last) }

        assertThat(result.failedCodes()).containsExactly(bad to fault.expected.code)
        assertThat(listOf(first, last).map { env.saved(it).status }).containsOnly(ReservationStatus.PENDING)
        assertThat(env.groupsOf(company)).isEqualTo(groupsBefore)
    }

    @Test
    fun `걸린 건이 여럿이면 종류가 달라도 모두 요청 순서로 돌려준다`() {
        val company = UUID.randomUUID()
        val (ok1, ok2) = booked(company, 2).map { it.second }
        val overlapped = faulty(Fault.CONTRACT_OVERLAP, company)
        val rejected = faulty(Fault.REJECTED, company)
        val unknown = UUID.randomUUID()

        val result = env.unchangedAfter(ok1, ok2, overlapped, rejected) { approve(ok1, overlapped, ok2, rejected, unknown) }

        assertThat(result.failedCodes()).containsExactly(
            overlapped to ReservationResult.STOP_UNDER_CONTRACT.code,
            rejected to ReservationResult.RESERVATION_INVALID_STATE_TRANSITION.code,
            unknown to ReservationResult.BOOKING_NOT_FOUND.code,
        )
        assertThat(env.groupsOf(company)).isEmpty()
    }

    @Test
    fun `한 부킹이 상태와 계약 겹침에 함께 걸리면 R0006 하나만 준다`() {
        val company = UUID.randomUUID()
        val approvedStop = env.stop()
        val approved = env.bookApproved(company, approvedStop)
        val rejectedStop = env.stop()
        val rejected = env.book(company, rejectedStop).also { env.bookings.reject(admin, it, "반려") }
        listOf(approvedStop, rejectedStop).forEach { env.insertContract(it, start.kst(), start.plusDays(1).kst()) }

        val result = approve(approved, rejected)

        assertThat(result.failedCodes()).containsExactly(
            approved to ReservationResult.RESERVATION_INVALID_STATE_TRANSITION.code,
            rejected to ReservationResult.RESERVATION_INVALID_STATE_TRANSITION.code,
        )
        assertThat(result.failures().flatMap { it.conflicts }).isEmpty()
    }

    @Test
    fun `건별 실패에는 코드와 안내가 있고 정류장 이름은 부킹이 있을 때만 나온다`() {
        val company = UUID.randomUUID()
        val stop = env.stop()
        val rejected = env.book(company, stop).also { env.bookings.reject(admin, it, "반려") }
        val unknown = UUID.randomUUID()

        val failures = approve(rejected, unknown).failures()

        assertThat(failures.map { it.stopName }).containsExactly(stop.stopName, null)
        assertThat(failures.map { it.message }).allMatch { it.isNotBlank() }
        assertThat(failures.flatMap { it.conflicts }).isEmpty()
    }

    @ParameterizedTest
    @CsvSource(
        "-10, 0, 0, 0, ACTIVE, true",
        "-10, 0, 0, 1, ACTIVE, false",
        "10, 0, 40, 0, ACTIVE, true",
        "10, -1, 40, 0, ACTIVE, false",
        "40, 0, 70, 0, ACTIVE, true",
        "-10, 0, 40, 0, ACTIVE, false",
        "3, 0, 5, 0, PENDING, false",
        "3, 0, 5, 0, CANCELLED, true",
        "3, 0, 5, 0, EXPIRED, true",
    )
    fun `넣은 기간의 시작일 0시부터 종료일 다음 날 0시 앞까지와 겹치는 점유 계약만 승인을 막는다`(
        startDays: Long,
        startSeconds: Long,
        endDays: Long,
        endSeconds: Long,
        status: ContractStatus,
        approvable: Boolean,
    ) {
        val stop = env.stop()
        val id = env.book(UUID.randomUUID(), stop)
        env.insertContract(
            stop,
            start.plusDays(startDays).kst().plusSeconds(startSeconds),
            start.plusDays(endDays).kst().plusSeconds(endSeconds),
            status,
        )
        val command = env.approvalOf(id, start = start, end = end)

        val checked = env.unchangedAfter(id) { env.bookings.checkApproval(command) }
        val approved = env.bookings.approve(admin, command)

        if (approvable) {
            checked.assertCheckPassed()
            approved.approvedGroupId()
        } else {
            assertThat(checked.failedCodes()).containsExactly(id to ReservationResult.STOP_UNDER_CONTRACT.code)
            assertThat(approved).isEqualTo(checked)
            assertThat(env.saved(id).status).isEqualTo(ReservationStatus.PENDING)
        }
    }

    @Test
    fun `겹친 계약마다 계약자와 한국 날짜의 시작일과 종료일이 나오고 회원이 없는 계약은 계약 이름만 나온다`() {
        val stop = env.stop()
        val id = env.book(UUID.randomUUID(), stop)
        val member = UUID.randomUUID()
        val withMember = env.insertContractRow(
            stop,
            start.minusDays(5).kst().withOffsetSameInstant(ZoneOffset.UTC),
            start.plusDays(3).kst().withOffsetSameInstant(ZoneOffset.UTC),
            memberId = member,
            name = "테스트 계약 가",
        )
        val withoutMember = env.insertContractRow(stop, start.plusDays(3).kst(), start.plusDays(10).kst().plusHours(12), name = "테스트 계약 나")

        val failure = env.bookings.approve(admin, env.approvalOf(id, start = start, end = start.plusDays(29))).failures().single()

        assertThat(failure.bookingId).isEqualTo(id)
        assertThat(failure.errorCode).isEqualTo(ReservationResult.STOP_UNDER_CONTRACT.code)
        assertThat(failure.stopName).isEqualTo(stop.stopName)
        assertThat(failure.message).isNotBlank().isNotEqualTo(ReservationResult.STOP_UNDER_CONTRACT.message)
        assertThat(failure.conflicts).containsExactlyInAnyOrder(
            ApprovalConflict(withMember, member, "테스트 계약 가", start.minusDays(5), start.plusDays(2)),
            ApprovalConflict(withoutMember, null, "테스트 계약 나", start.plusDays(3), start.plusDays(10)),
        )
    }

    @Test
    fun `미리 확인은 아무것도 저장하지 않고 승인과 같은 결과를 준다`() {
        val company = UUID.randomUUID()
        val ids = booked(company, 3).map { it.second }
        val failing = UUID.randomUUID()
        val blocked = faulty(Fault.CONTRACT_OVERLAP, failing)
        val free = env.book(failing, env.stop())

        val passed = env.unchangedAfter(*ids.toTypedArray()) { check(*ids.toTypedArray()) }
        val rejected = env.unchangedAfter(blocked, free) { check(free, blocked) }

        passed.assertCheckPassed()
        assertThat(env.groupsOf(company)).isEmpty()
        assertThat(rejected.failedCodes()).containsExactly(blocked to ReservationResult.STOP_UNDER_CONTRACT.code)
        assertThat(approve(free, blocked)).isEqualTo(rejected)
        approve(*ids.toTypedArray()).approvedGroupId()
        assertThat(env.groupsOf(company)).hasSize(1)
    }

    @Test
    fun `미리 확인 뒤에 계약이 생기면 승인이 그 계약으로 거절한다`() {
        val stop = env.stop()
        val id = env.book(UUID.randomUUID(), stop)
        val command = env.approvalOf(id, start = start, end = end)
        env.bookings.checkApproval(command).assertCheckPassed()
        val contractId = env.insertContractRow(stop, start.plusDays(1).kst(), start.plusDays(2).kst())

        val failure = env.bookings.approve(admin, command).failures().single()

        assertThat(failure.errorCode).isEqualTo(ReservationResult.STOP_UNDER_CONTRACT.code)
        assertThat(failure.conflicts.map { it.contractId }).containsExactly(contractId)
        assertThat(env.saved(id).status).isEqualTo(ReservationStatus.PENDING)
    }

    /** 미리 확인과 승인이 모두 [expected] 예외로 끝나고 부킹이 그대로인지 확인한다 */
    private fun assertBothRejected(
        expected: Result,
        ids: List<UUID>,
        command: ApproveBookingsCommand,
    ) {
        env.unchangedAfter(*ids.toTypedArray()) {
            assertRejected(expected) { env.bookings.checkApproval(command) }
            assertRejected(expected) { env.bookings.approve(admin, command) }
        }
    }

    @Test
    fun `종료일이 시작일보다 앞이면 400이고 같은 날은 된다`() {
        val id = env.book(UUID.randomUUID(), env.stop())

        assertBothRejected(CommonResult.VALIDATION_FAIL, listOf(id), env.approvalOf(id, start = start, end = start.minusDays(1)))
        env.bookings.checkApproval(env.approvalOf(id, start = start, end = start)).assertCheckPassed()
        val groupId = env.approveAll(id, start = start, end = start)

        assertThat(env.savedGroup(groupId).contractEndDate).isEqualTo(start)
    }

    @Test
    fun `시작일이 어제면 400이고 오늘은 된다`() {
        val id = env.book(UUID.randomUUID(), env.stop())

        assertBothRejected(CommonResult.VALIDATION_FAIL, listOf(id), env.approvalOf(id, start = today().minusDays(1)))
        env.bookings.checkApproval(env.approvalOf(id, start = today())).assertCheckPassed()
        val groupId = env.approveAll(id, start = today())

        assertThat(env.savedGroup(groupId).contractStartDate).isEqualTo(today())
    }

    @Test
    fun `부킹 목록이 비었거나 100건을 넘거나 겹치면 400이다`() {
        val id = env.book(UUID.randomUUID(), env.stop())
        val tooMany = (List(100) { UUID.randomUUID() } + id).toTypedArray()

        listOf(env.approvalOf(), env.approvalOf(*tooMany), env.approvalOf(id, id)).forEach { command ->
            assertBothRejected(CommonResult.VALIDATION_FAIL, listOf(id), command)
        }
    }

    @Test
    fun `100건까지는 받고 없는 부킹은 건별로 R0017이다`() {
        val ids = List(100) { UUID.randomUUID() }

        val result = env.bookings.checkApproval(env.approvalOf(*ids.toTypedArray()))

        assertThat(result.failedCodes()).containsExactlyElementsOf(ids.map { it to ReservationResult.BOOKING_NOT_FOUND.code })
    }

    @Test
    fun `계약 대상이 없으면 R0018이고 사용 중지면 R0019다`() {
        val company = UUID.randomUUID()
        val id = env.book(company, env.stop())
        val inactive = env.contractTarget(status = ContractTargetStatus.INACTIVE)

        assertBothRejected(ReservationResult.CONTRACT_TARGET_NOT_FOUND, listOf(id), env.approvalOf(id, targetId = UUID.randomUUID()))
        assertBothRejected(ReservationResult.CONTRACT_TARGET_INACTIVE, listOf(id), env.approvalOf(id, targetId = inactive))

        assertThat(env.groupsOf(company)).isEmpty()
    }

    @Test
    fun `회사가 다른 부킹이 섞이면 R0021이고 아무것도 저장되지 않는다`() {
        val companyA = UUID.randomUUID()
        val companyB = UUID.randomUUID()
        val a = env.book(companyA, env.stop())
        val b = env.book(companyB, env.stop())

        assertBothRejected(ReservationResult.BOOKING_AGENCY_MIXED, listOf(a, b), env.approvalOf(a, b))

        assertThat(env.groupsOf(companyA) + env.groupsOf(companyB)).isEmpty()
    }

    @Test
    fun `없는 부킹과 회원 예약은 회사를 볼 때 세지 않고 건별로 R0017이다`() {
        val company = UUID.randomUUID()
        val id = env.book(company, env.stop())
        val unknown = UUID.randomUUID()
        val member = env.reserved(UUID.randomUUID(), env.stop())

        val result = env.unchangedAfter(id, member) { approve(id, unknown, member) }

        assertThat(result.failedCodes()).containsExactly(
            unknown to ReservationResult.BOOKING_NOT_FOUND.code,
            member to ReservationResult.BOOKING_NOT_FOUND.code,
        )
    }
}
