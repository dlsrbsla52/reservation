package com.media.bus.reservation.booking.service

import com.media.bus.common.result.Result
import com.media.bus.common.result.type.CommonResult
import com.media.bus.reservation.booking.dto.ConfirmBookingsCommand
import com.media.bus.reservation.booking.dto.ConfirmConflict
import com.media.bus.reservation.booking.dto.ConfirmItemCommand
import com.media.bus.reservation.booking.dto.ConfirmNotes
import com.media.bus.reservation.booking.dto.ConfirmResult
import com.media.bus.reservation.booking.dto.PartnerBookingSearchCondition
import com.media.bus.reservation.booking.entity.enums.BookingAction
import com.media.bus.reservation.booking.entity.enums.BookingActorType
import com.media.bus.reservation.booking.entity.enums.UnitPriceSource
import com.media.bus.reservation.contract.entity.enums.ContractStatus
import com.media.bus.reservation.contract.pricing.PaymentPlan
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
import java.math.BigDecimal
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.*

/** 같은 회사 가부킹 완료의 전체 확정과 미리 확인. 하나라도 걸리면 아무것도 저장하지 않는다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(60)
@DisplayName("파트너 부킹 전체 확정")
class PartnerBookingConfirmSpecTest {

    private val env = BookingTestEnv.h2()

    private val admin = UUID.randomUUID()
    private val start = today().plusDays(30)
    private val end = start.plusDays(9)

    @AfterAll
    fun tearDown() = env.close()

    /** 회사의 정류장 [count]곳을 신청하고 승인해 정류장과 부킹 ID를 돌려준다 */
    private fun approved(company: UUID, count: Int): List<Pair<StopInfo, UUID>> = List(count) {
        val stop = env.stop()
        stop to env.bookApproved(company, stop)
    }

    private fun commandOf(vararg ids: UUID, items: List<ConfirmItemCommand> = ids.map { env.itemOf(it) }): ConfirmBookingsCommand =
        env.confirmOf(*ids, start = start, end = end, items = items)

    private fun confirm(vararg ids: UUID, items: List<ConfirmItemCommand> = ids.map { env.itemOf(it) }): ConfirmResult =
        env.bookings.confirm(admin, commandOf(*ids, items = items))

    private fun check(vararg ids: UUID): ConfirmResult = env.bookings.checkConfirm(commandOf(*ids))

    private fun condition(
        agencyId: UUID? = null,
        status: ReservationStatus? = null,
        confirmGroupId: UUID? = null,
        endedOnly: Boolean = false,
    ) = PartnerBookingSearchCondition(status, agencyId, null, null, null, null, confirmGroupId, endedOnly)

    private fun searchIds(condition: PartnerBookingSearchCondition): List<UUID> =
        env.bookings.searchForAdmin(condition, 0, 100).items.map { it.bookingId }

    @Test
    fun `3건을 확정하면 그룹 하나와 부킹마다 받은 값의 줄 하나가 생기고 이력은 부킹마다 한 줄이며 만료가 없어진다`() {
        val company = UUID.randomUUID()
        val ids = approved(company, 3).map { it.second }
        ids.forEach { env.setHoldExpiresAt(it, OffsetDateTime.now(KST).plusDays(3)) }
        val target = env.contractTarget()
        val bookingDate = today().minusDays(3)
        val items = listOf(
            env.itemOf(
                ids[0],
                unitPrice = BigDecimal("123000"),
                unitPriceSource = UnitPriceSource.MANUAL,
                regionName = "테스트 지역",
                notes = ConfirmNotes("시안 메모", "보고 메모", "교체 메모", "비고 메모"),
            ),
            env.itemOf(ids[1], unitPriceSource = UnitPriceSource.STOP),
            env.itemOf(ids[2], unitPriceSource = UnitPriceSource.GRADE),
        )

        val result = env.bookings.confirm(
            admin,
            env.confirmOf(
                *ids.toTypedArray(),
                start = start,
                end = end,
                targetId = target,
                bookingDate = bookingDate,
                paymentType = PaymentPlan.LUMP_SUM,
                items = items,
            ),
        )

        val groupId = result.confirmedGroupId()
        assertThat(env.groupsOf(company))
            .containsExactly(SavedConfirmGroup(groupId, company, target, bookingDate, start, end, PaymentPlan.LUMP_SUM, admin, null))
        assertThat(ids.map { env.saved(it).status }).containsOnly(ReservationStatus.CONFIRMED)
        assertThat(ids.map { env.saved(it).holdExpiresAt }).containsOnly(null)
        assertThat(ids.map { env.confirmGroupIdOf(it) }).containsOnly(groupId)
        assertThat(ids.map { env.itemsOf(it) }).containsExactlyElementsOf(items.map { listOf(it.toSaved(groupId, admin)) })
        ids.forEach { id ->
            val history = env.historyOf(id)
            assertThat(history.map { it.action }).containsExactly(BookingAction.REQUESTED, BookingAction.APPROVED, BookingAction.CONFIRMED)
            assertThat(history.last().fromStatus to history.last().toStatus).isEqualTo(ReservationStatus.APPROVED to ReservationStatus.CONFIRMED)
            assertThat(history.last().actorType to history.last().actorId).isEqualTo(BookingActorType.ADMIN to admin)
            assertThat(history.last().holdExpiresAt).isNull()
        }
    }

    @Test
    fun `만료 시각이 지났지만 정리되지 않은 가부킹 완료도 확정되고 만료가 없어진다`() {
        val id = env.bookApproved(UUID.randomUUID(), env.stop())
        env.passHold(id)

        env.confirmAll(id)

        assertThat(env.saved(id).status).isEqualTo(ReservationStatus.CONFIRMED)
        assertThat(env.saved(id).holdExpiresAt).isNull()
    }

    @Test
    fun `확정한 부킹의 조회에는 확정 정보가 나오고 가부킹 완료와 되돌린 부킹에는 없다`() {
        val company = UUID.randomUUID()
        val (confirmed, approvedOnly) = approved(company, 2).map { it.second }
        val target = env.contractTarget()
        val item = env.itemOf(confirmed, regionName = "테스트 지역", notes = ConfirmNotes("시안", null, null, "비고"))
        val groupId = env.confirmAll(confirmed, start = start, end = end, targetId = target, items = listOf(item))
        val expected = env.expectedConfirmation(groupId, item, target, start, end)
        val shown = mapOf(confirmed to expected, approvedOnly to null)

        assertConfirmation(env.bookings.findDetailForAdmin(confirmed).booking.confirmation, expected)
        assertConfirmation(env.bookings.findDetail(company, confirmed).booking.confirmation, expected)
        assertConfirmation(env.bookings.findPage(company, null, null, 0, 20).items.associate { it.bookingId to it.confirmation }, shown)
        assertConfirmation(
            env.bookings.searchForAdmin(condition(agencyId = company), 0, 20).items.associate { it.bookingId to it.confirmation },
            shown,
        )
        assertConfirmation(env.bookings.findByIds(listOf(confirmed, approvedOnly)).associate { it.bookingId to it.confirmation }, shown)

        env.bookings.revertConfirm(admin, confirmed, "되돌리기")

        assertThat(env.bookings.findDetailForAdmin(confirmed).booking.confirmation).isNull()
        assertThat(env.confirmGroupIdOf(confirmed)).isEqualTo(groupId)
    }

    @Test
    fun `확정한 뒤 정류장 이름과 번호와 등급이 바뀌어도 저장된 값과 조회의 확정 정보는 그대로다`() {
        val company = UUID.randomUUID()
        val stop = env.stop()
        val id = env.bookApproved(company, stop)
        val target = env.contractTarget()
        val item = env.itemOf(id)
        val groupId = env.confirmAll(id, start = start, end = end, targetId = target, items = listOf(item), adminId = admin)

        env.putStop(stop.copy(stopName = "바뀐 정류장 이름", arsNo = "99999", bookable = false))

        assertThat(env.currentItem(id)).isEqualTo(item.toSaved(groupId, admin))
        assertConfirmation(env.bookings.findDetailForAdmin(id).booking.confirmation, env.expectedConfirmation(groupId, item, target, start, end))
    }

    @Test
    fun `부킹 관리 검색은 확정 그룹으로 거른다`() {
        val company = UUID.randomUUID()
        val ids = approved(company, 3).map { it.second }
        val first = env.confirmAll(ids[0], ids[1])
        val second = env.confirmAll(ids[2])

        assertThat(searchIds(condition(confirmGroupId = first))).containsExactlyInAnyOrder(ids[0], ids[1])
        assertThat(searchIds(condition(confirmGroupId = second))).containsExactly(ids[2])
        assertThat(searchIds(condition(confirmGroupId = first, agencyId = UUID.randomUUID()))).isEmpty()
    }

    @Test
    fun `종료일 지남은 확정 가운데 확정 종료일이 오늘보다 앞인 것만 고르고 되돌린 부킹은 빠진다`() {
        val company = UUID.randomUUID()
        val (ended, endsToday, endsTomorrow, reverted, approvedOnly) = approved(company, 5).map { it.second }
        val groups = listOf(ended, endsToday, endsTomorrow, reverted).map { env.confirmAll(it, start = today()) }
        listOf(today().minusDays(1), today(), today().plusDays(1), today().minusDays(1)).zip(groups).forEach { (endDate, groupId) ->
            env.setGroupPeriod(groupId, endDate.minusDays(10), endDate)
        }
        env.bookings.revertConfirm(admin, reverted, "되돌리기")

        assertThat(searchIds(condition(agencyId = company, endedOnly = true))).containsExactly(ended)
        assertThat(searchIds(condition(agencyId = company, endedOnly = true, status = ReservationStatus.CONFIRMED))).containsExactly(ended)
        assertThat(searchIds(condition(agencyId = company, endedOnly = true, status = ReservationStatus.APPROVED))).isEmpty()
        assertThat(searchIds(condition(agencyId = company)))
            .containsExactlyInAnyOrder(ended, endsToday, endsTomorrow, reverted, approvedOnly)
    }

    /** 확정을 막는 부킹의 종류와 그 코드 */
    enum class Fault(
        val expected: ReservationResult,
    ) {
        NOT_FOUND(ReservationResult.BOOKING_NOT_FOUND),
        MEMBER_RESERVATION(ReservationResult.BOOKING_NOT_FOUND),
        PENDING(ReservationResult.RESERVATION_INVALID_STATE_TRANSITION),
        REJECTED(ReservationResult.RESERVATION_INVALID_STATE_TRANSITION),
        CONFIRMED(ReservationResult.RESERVATION_INVALID_STATE_TRANSITION),
        NO_GRADE(ReservationResult.STOP_NOT_BOOKABLE),
        NO_UNIT_PRICE(ReservationResult.BOOKING_UNIT_PRICE_MISSING),
        CONTRACT_OVERLAP(ReservationResult.STOP_UNDER_CONTRACT),
    }

    /** 걸리는 부킹 하나와 iam이 넘길 그 부킹의 값을 만든다 */
    private fun faulty(fault: Fault, company: UUID): Pair<UUID, ConfirmItemCommand> {
        val id = when (fault) {
            Fault.NOT_FOUND -> UUID.randomUUID()
            Fault.MEMBER_RESERVATION -> env.reserved(UUID.randomUUID(), env.stop())
            Fault.PENDING -> env.book(company, env.stop())
            Fault.REJECTED -> env.book(company, env.stop()).also { env.bookings.reject(admin, it, "반려") }
            Fault.CONFIRMED -> env.bookConfirmed(company, env.stop())
            Fault.NO_GRADE, Fault.NO_UNIT_PRICE -> env.bookApproved(company, env.stop())
            Fault.CONTRACT_OVERLAP -> env.stop().let { stop ->
                env.bookApproved(company, stop).also { env.insertContract(stop, start.kst(), start.plusDays(1).kst()) }
            }
        }
        val item = when (fault) {
            Fault.NO_GRADE -> env.itemOf(id, grade = null)
            Fault.NO_UNIT_PRICE -> env.itemOf(id, unitPrice = null)
            else -> env.itemOf(id)
        }

        return id to item
    }

    @ParameterizedTest
    @EnumSource(Fault::class)
    fun `3건 가운데 하나라도 걸리면 셋 다 그대로이고 그룹과 줄과 이력이 생기지 않는다`(fault: Fault) {
        val company = UUID.randomUUID()
        val first = env.bookApproved(company, env.stop())
        val (bad, badItem) = faulty(fault, company)
        val last = env.bookApproved(company, env.stop())
        val existing = if (fault == Fault.NOT_FOUND) listOf(first, last) else listOf(first, bad, last)
        val groupsBefore = env.groupsOf(company)

        val result = env.unchangedAfter(*existing.toTypedArray()) {
            confirm(first, bad, last, items = listOf(env.itemOf(first), badItem, env.itemOf(last)))
        }

        assertThat(result.failedCodes()).containsExactly(bad to fault.expected.code)
        assertThat(listOf(first, last).map { env.saved(it).status }).containsOnly(ReservationStatus.APPROVED)
        assertThat(listOf(first, last).flatMap { env.itemsOf(it) }).isEmpty()
        assertThat(env.groupsOf(company)).isEqualTo(groupsBefore)
    }

    @Test
    fun `걸린 건이 여럿이면 종류가 달라도 모두 요청 순서로 돌려준다`() {
        val company = UUID.randomUUID()
        val (ok1, ok2) = approved(company, 2).map { it.second }
        val (overlapped, overlappedItem) = faulty(Fault.CONTRACT_OVERLAP, company)
        val (noGrade, noGradeItem) = faulty(Fault.NO_GRADE, company)
        val (noPrice, noPriceItem) = faulty(Fault.NO_UNIT_PRICE, company)
        val (pending, pendingItem) = faulty(Fault.PENDING, company)
        val unknown = UUID.randomUUID()
        val ids = listOf(ok1, overlapped, noGrade, ok2, noPrice, pending, unknown)
        val items = listOf(env.itemOf(ok1), overlappedItem, noGradeItem, env.itemOf(ok2), noPriceItem, pendingItem, env.itemOf(unknown))

        val result = env.unchangedAfter(*ids.dropLast(1).toTypedArray()) { confirm(*ids.toTypedArray(), items = items) }

        assertThat(result.failedCodes()).containsExactly(
            overlapped to ReservationResult.STOP_UNDER_CONTRACT.code,
            noGrade to ReservationResult.STOP_NOT_BOOKABLE.code,
            noPrice to ReservationResult.BOOKING_UNIT_PRICE_MISSING.code,
            pending to ReservationResult.RESERVATION_INVALID_STATE_TRANSITION.code,
            unknown to ReservationResult.BOOKING_NOT_FOUND.code,
        )
        assertThat(env.groupsOf(company)).isEmpty()
    }

    @Test
    fun `한 부킹이 여러 규칙에 걸리면 없음 상태 등급 단가 계약 겹침 순서로 앞의 코드 하나만 준다`() {
        val company = UUID.randomUUID()
        val withContract = { id: UUID ->
            id.also { env.insertContract(checkNotNull(env.partnerStopOf(it)), start.kst(), start.plusDays(1).kst()) }
        }
        val unknown = UUID.randomUUID()
        val pending = withContract(env.book(company, env.stop()))
        val noGrade = withContract(env.bookApproved(company, env.stop()))
        val noPrice = withContract(env.bookApproved(company, env.stop()))
        val overlapped = withContract(env.bookApproved(company, env.stop()))
        val items = listOf(
            env.itemOf(unknown, grade = null, unitPrice = null),
            env.itemOf(pending, grade = null, unitPrice = null),
            env.itemOf(noGrade, grade = null, unitPrice = null),
            env.itemOf(noPrice, unitPrice = null),
            env.itemOf(overlapped),
        )

        val result = confirm(unknown, pending, noGrade, noPrice, overlapped, items = items)

        assertThat(result.failedCodes()).containsExactly(
            unknown to ReservationResult.BOOKING_NOT_FOUND.code,
            pending to ReservationResult.RESERVATION_INVALID_STATE_TRANSITION.code,
            noGrade to ReservationResult.STOP_NOT_BOOKABLE.code,
            noPrice to ReservationResult.BOOKING_UNIT_PRICE_MISSING.code,
            overlapped to ReservationResult.STOP_UNDER_CONTRACT.code,
        )
        assertThat(result.failures().dropLast(1).flatMap { it.conflicts }).isEmpty()
        assertThat(result.failures().last().conflicts).hasSize(1)
    }

    @Test
    fun `건별 실패에는 코드와 안내가 있고 정류장 이름은 부킹이 있을 때만 나온다`() {
        val company = UUID.randomUUID()
        val stop = env.stop()
        val rejected = env.book(company, stop).also { env.bookings.reject(admin, it, "반려") }
        val unknown = UUID.randomUUID()

        val failures = confirm(rejected, unknown).failures()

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
    fun `넣은 기간의 시작일 0시부터 종료일 다음 날 0시 앞까지와 겹치는 점유 계약만 확정을 막는다`(
        startDays: Long,
        startSeconds: Long,
        endDays: Long,
        endSeconds: Long,
        status: ContractStatus,
        confirmable: Boolean,
    ) {
        val stop = env.stop()
        val id = env.bookApproved(UUID.randomUUID(), stop)
        env.insertContract(
            stop,
            start.plusDays(startDays).kst().plusSeconds(startSeconds),
            start.plusDays(endDays).kst().plusSeconds(endSeconds),
            status,
        )
        val command = commandOf(id)

        val checked = env.unchangedAfter(id) { env.bookings.checkConfirm(command) }
        val confirmed = env.bookings.confirm(admin, command)

        if (confirmable) {
            checked.assertCheckPassed()
            confirmed.confirmedGroupId()
        } else {
            assertThat(checked.failedCodes()).containsExactly(id to ReservationResult.STOP_UNDER_CONTRACT.code)
            assertThat(confirmed).isEqualTo(checked)
            assertThat(env.saved(id).status).isEqualTo(ReservationStatus.APPROVED)
        }
    }

    @Test
    fun `겹친 계약마다 계약자와 한국 날짜의 시작일과 종료일이 나오고 회원이 없는 계약은 계약 이름만 나온다`() {
        val stop = env.stop()
        val id = env.bookApproved(UUID.randomUUID(), stop)
        val member = UUID.randomUUID()
        val withMember = env.insertContractRow(
            stop,
            start.minusDays(5).kst().withOffsetSameInstant(ZoneOffset.UTC),
            start.plusDays(3).kst().withOffsetSameInstant(ZoneOffset.UTC),
            memberId = member,
            name = "테스트 계약 가",
        )
        val withoutMember = env.insertContractRow(stop, start.plusDays(3).kst(), start.plusDays(10).kst().plusHours(12), name = "테스트 계약 나")

        val failure = env.bookings.confirm(admin, env.confirmOf(id, start = start, end = start.plusDays(29))).failures().single()

        assertThat(failure.bookingId).isEqualTo(id)
        assertThat(failure.errorCode).isEqualTo(ReservationResult.STOP_UNDER_CONTRACT.code)
        assertThat(failure.stopName).isEqualTo(stop.stopName)
        assertThat(failure.message).isNotBlank().isNotEqualTo(ReservationResult.STOP_UNDER_CONTRACT.message)
        assertThat(failure.conflicts).containsExactlyInAnyOrder(
            ConfirmConflict(withMember, member, "테스트 계약 가", start.minusDays(5), start.plusDays(2)),
            ConfirmConflict(withoutMember, null, "테스트 계약 나", start.plusDays(3), start.plusDays(10)),
        )
    }

    @Test
    fun `미리 확인은 아무것도 저장하지 않고 확정과 같은 결과를 준다`() {
        val company = UUID.randomUUID()
        val ids = approved(company, 3).map { it.second }
        val failing = UUID.randomUUID()
        val (blocked, blockedItem) = faulty(Fault.CONTRACT_OVERLAP, failing)
        val (noPrice, noPriceItem) = faulty(Fault.NO_UNIT_PRICE, failing)
        val free = env.bookApproved(failing, env.stop())
        val failingCommand = commandOf(free, blocked, noPrice, items = listOf(env.itemOf(free), blockedItem, noPriceItem))

        val passed = env.unchangedAfter(*ids.toTypedArray()) { check(*ids.toTypedArray()) }
        val rejected = env.unchangedAfter(blocked, noPrice, free) { env.bookings.checkConfirm(failingCommand) }

        passed.assertCheckPassed()
        assertThat(env.groupsOf(company)).isEmpty()
        assertThat(rejected.failedCodes()).containsExactly(
            blocked to ReservationResult.STOP_UNDER_CONTRACT.code,
            noPrice to ReservationResult.BOOKING_UNIT_PRICE_MISSING.code,
        )
        assertThat(env.bookings.confirm(admin, failingCommand)).isEqualTo(rejected)
        confirm(*ids.toTypedArray()).confirmedGroupId()
        assertThat(env.groupsOf(company)).hasSize(1)
    }

    @Test
    fun `미리 확인 뒤에 계약이 생기면 확정이 그 계약으로 거절한다`() {
        val stop = env.stop()
        val id = env.bookApproved(UUID.randomUUID(), stop)
        val command = commandOf(id)
        env.bookings.checkConfirm(command).assertCheckPassed()
        val contractId = env.insertContractRow(stop, start.plusDays(1).kst(), start.plusDays(2).kst())

        val failure = env.bookings.confirm(admin, command).failures().single()

        assertThat(failure.errorCode).isEqualTo(ReservationResult.STOP_UNDER_CONTRACT.code)
        assertThat(failure.conflicts.map { it.contractId }).containsExactly(contractId)
        assertThat(env.saved(id).status).isEqualTo(ReservationStatus.APPROVED)
    }

    /** 미리 확인과 확정이 모두 [expected] 예외로 끝나고 부킹이 그대로인지 확인한다 */
    private fun assertBothRejected(
        expected: Result,
        ids: List<UUID>,
        command: ConfirmBookingsCommand,
    ) {
        env.unchangedAfter(*ids.toTypedArray()) {
            assertRejected(expected) { env.bookings.checkConfirm(command) }
            assertRejected(expected) { env.bookings.confirm(admin, command) }
        }
    }

    @Test
    fun `종료일이 시작일보다 앞이면 400이고 같은 날은 된다`() {
        val id = env.bookApproved(UUID.randomUUID(), env.stop())

        assertBothRejected(CommonResult.VALIDATION_FAIL, listOf(id), env.confirmOf(id, start = start, end = start.minusDays(1)))
        env.bookings.checkConfirm(env.confirmOf(id, start = start, end = start)).assertCheckPassed()
        val groupId = env.confirmAll(id, start = start, end = start)

        assertThat(env.savedGroup(groupId).contractEndDate).isEqualTo(start)
    }

    @Test
    fun `시작일이 어제여도 되고 부킹일은 지난 날도 앞날도 된다`() {
        val past = env.bookApproved(UUID.randomUUID(), env.stop())
        val future = env.bookApproved(UUID.randomUUID(), env.stop())
        val yesterday = today().minusDays(1)

        env.bookings.checkConfirm(env.confirmOf(past, start = yesterday, bookingDate = today().minusYears(1))).assertCheckPassed()
        val pastGroup = env.confirmAll(past, start = yesterday, bookingDate = today().minusYears(1))
        val futureGroup = env.confirmAll(future, start = yesterday, bookingDate = today().plusYears(1))

        assertThat(env.savedGroup(pastGroup).let { it.contractStartDate to it.bookingDate }).isEqualTo(yesterday to today().minusYears(1))
        assertThat(env.savedGroup(futureGroup).bookingDate).isEqualTo(today().plusYears(1))
    }

    @Test
    fun `부킹 목록이 비었거나 100건을 넘거나 겹치면 400이다`() {
        val id = env.bookApproved(UUID.randomUUID(), env.stop())
        val tooMany = (List(100) { UUID.randomUUID() } + id).toTypedArray()

        listOf(env.confirmOf(), env.confirmOf(*tooMany), env.confirmOf(id, id)).forEach { command ->
            assertBothRejected(CommonResult.VALIDATION_FAIL, listOf(id), command)
        }
    }

    @Test
    fun `items가 부킹 목록과 하나씩 맞지 않으면 400이다`() {
        val company = UUID.randomUUID()
        val (a, b) = approved(company, 2).map { it.second }
        val outside = env.bookApproved(company, env.stop())

        val commands = listOf(
            env.confirmOf(a, b, items = listOf(env.itemOf(a))),
            env.confirmOf(a, items = listOf(env.itemOf(a), env.itemOf(outside))),
            env.confirmOf(a, b, items = listOf(env.itemOf(a), env.itemOf(a))),
            env.confirmOf(a, items = listOf(env.itemOf(a), env.itemOf(a))),
            env.confirmOf(a, b, items = emptyList()),
        )

        commands.forEach { command -> assertBothRejected(CommonResult.VALIDATION_FAIL, listOf(a, b, outside), command) }
        assertThat(env.groupsOf(company)).isEmpty()
    }

    @Test
    fun `단가가 0 이하이거나 원 미만이거나 지역과 글자 칸이 길면 400이고 경계값은 된다`() {
        val id = env.bookApproved(UUID.randomUUID(), env.stop())
        val long = { length: Int -> "가".repeat(length) }
        val notesWith = { length: Int, index: Int ->
            val values = List(4) { if (it == index) long(length) else null }
            ConfirmNotes(values[0], values[1], values[2], values[3])
        }
        val invalid = listOf(BigDecimal.ZERO, BigDecimal("-1"), BigDecimal("0.5"), BigDecimal("1000.5")).map { env.itemOf(id, unitPrice = it) } +
            env.itemOf(id, regionName = long(101)) +
            List(4) { env.itemOf(id, notes = notesWith(501, it)) }
        val boundary = env.itemOf(
            id,
            unitPrice = BigDecimal.ONE,
            regionName = long(100),
            notes = ConfirmNotes(long(500), long(500), long(500), long(500)),
        )

        invalid.forEach { item -> assertBothRejected(CommonResult.VALIDATION_FAIL, listOf(id), env.confirmOf(id, items = listOf(item))) }
        env.bookings.checkConfirm(env.confirmOf(id, items = listOf(boundary))).assertCheckPassed()
        val groupId = env.confirmAll(id, items = listOf(boundary), adminId = admin)

        assertThat(env.currentItem(id)).isEqualTo(boundary.toSaved(groupId, admin))
    }

    @Test
    fun `100건까지는 받고 없는 부킹은 건별로 R0017이다`() {
        val ids = List(100) { UUID.randomUUID() }

        val result = env.bookings.checkConfirm(env.confirmOf(*ids.toTypedArray()))

        assertThat(result.failedCodes()).containsExactlyElementsOf(ids.map { it to ReservationResult.BOOKING_NOT_FOUND.code })
    }

    @Test
    fun `계약 대상이 없으면 R0018이고 사용 중지면 R0019다`() {
        val company = UUID.randomUUID()
        val id = env.bookApproved(company, env.stop())
        val inactive = env.contractTarget(status = ContractTargetStatus.INACTIVE)

        assertBothRejected(ReservationResult.CONTRACT_TARGET_NOT_FOUND, listOf(id), env.confirmOf(id, targetId = UUID.randomUUID()))
        assertBothRejected(ReservationResult.CONTRACT_TARGET_INACTIVE, listOf(id), env.confirmOf(id, targetId = inactive))

        assertThat(env.groupsOf(company)).isEmpty()
    }

    @Test
    fun `회사가 다른 부킹이 섞이면 R0021이고 아무것도 저장되지 않는다`() {
        val companyA = UUID.randomUUID()
        val companyB = UUID.randomUUID()
        val a = env.bookApproved(companyA, env.stop())
        val b = env.bookApproved(companyB, env.stop())

        assertBothRejected(ReservationResult.BOOKING_AGENCY_MIXED, listOf(a, b), env.confirmOf(a, b))

        assertThat(env.groupsOf(companyA) + env.groupsOf(companyB)).isEmpty()
    }

    @Test
    fun `없는 부킹과 회원 예약은 회사를 볼 때 세지 않고 건별로 R0017이다`() {
        val company = UUID.randomUUID()
        val id = env.bookApproved(company, env.stop())
        val unknown = UUID.randomUUID()
        val member = env.reserved(UUID.randomUUID(), env.stop())

        val result = env.unchangedAfter(id, member) { confirm(id, unknown, member) }

        assertThat(result.failedCodes()).containsExactly(
            unknown to ReservationResult.BOOKING_NOT_FOUND.code,
            member to ReservationResult.BOOKING_NOT_FOUND.code,
        )
    }
}
