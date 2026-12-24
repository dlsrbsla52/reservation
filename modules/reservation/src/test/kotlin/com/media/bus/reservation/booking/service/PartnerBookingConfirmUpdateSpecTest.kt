package com.media.bus.reservation.booking.service

import com.media.bus.common.result.type.CommonResult
import com.media.bus.reservation.booking.dto.BookingConfirmGroupView
import com.media.bus.reservation.booking.dto.ConfirmItemCommand
import com.media.bus.reservation.booking.dto.ConfirmNotes
import com.media.bus.reservation.booking.dto.ConfirmNotesChange
import com.media.bus.reservation.booking.dto.ConfirmOverrideCommand
import com.media.bus.reservation.booking.entity.enums.BookingAction
import com.media.bus.reservation.booking.entity.enums.BookingActorType
import com.media.bus.reservation.booking.entity.enums.UnitPriceSource
import com.media.bus.reservation.contract.pricing.PaymentPlan
import com.media.bus.reservation.contracttarget.entity.enums.ContractTargetStatus
import com.media.bus.reservation.reservation.dto.response.StopInfo
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.reservation.result.ReservationResult
import com.media.bus.reservation.support.*
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.*
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import java.math.BigDecimal
import java.util.*

/** 확정된 부킹의 확정 정보 고치기와 글자 칸 고치기. 확정 정보는 앞 그룹과 앞 줄을 두고 새 그룹과 새 줄로 옮긴다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(60)
@DisplayName("파트너 부킹 확정 정보 수정")
class PartnerBookingConfirmUpdateSpecTest {

    private val env = BookingTestEnv.h2()

    private val admin = UUID.randomUUID()
    private val editor = UUID.randomUUID()
    private val start = today().plusDays(30)
    private val end = start.plusDays(9)

    @AfterAll
    fun tearDown() = env.close()

    /** 확정 한 번의 결과 */
    private data class Confirmed(
        val stops: List<StopInfo>,
        val ids: List<UUID>,
        val groupId: UUID,
        val items: List<ConfirmItemCommand>,
    )

    /** 회사의 정류장 [count]곳을 신청하고 승인해 한 그룹으로 확정한다. 글자 칸은 채워 둔다 */
    private fun confirmedGroup(
        company: UUID,
        count: Int,
        targetId: UUID = env.contractTarget(),
    ): Confirmed {
        val stops = List(count) { env.stop() }
        val ids = stops.map { env.bookApproved(company, it) }
        val items = ids.mapIndexed { index, id ->
            env.itemOf(id, regionName = "테스트 지역 $index", notes = ConfirmNotes("시안 $index", "보고 $index", "교체 $index", "비고 $index"))
        }
        val groupId = env.confirmAll(
            *ids.toTypedArray(),
            start = start,
            end = end,
            targetId = targetId,
            paymentType = PaymentPlan.MONTHLY,
            adminId = admin,
            items = items,
        )

        return Confirmed(stops, ids, groupId, items)
    }

    @Test
    fun `확정한 셋 중 둘을 고치면 그 둘만 새 그룹으로 옮겨지고 앞 그룹과 앞 줄은 그대로다`() {
        val company = UUID.randomUUID()
        val oldTarget = env.contractTarget()
        val (_, ids, oldGroup, items) = confirmedGroup(company, 3, oldTarget)
        val oldGroupBefore = env.savedGroup(oldGroup)
        val oldItemsBefore = ids.map { env.savedItem(oldGroup, it) }
        val newTarget = env.contractTarget()
        val bookingDate = today().minusDays(7)

        val result = env.bookings.updateConfirm(
            editor,
            updateOf(
                ids[0],
                ids[1],
                start = start.plusDays(5),
                end = start.plusDays(40),
                targetId = newTarget,
                bookingDate = bookingDate,
                paymentType = PaymentPlan.LUMP_SUM,
            ),
        )

        val updated = result.updated()
        val newGroup = updated.groupId
        assertThat(newGroup).isNotEqualTo(oldGroup)
        assertThat(env.savedGroup(oldGroup)).isEqualTo(oldGroupBefore)
        assertThat(ids.map { env.savedItem(oldGroup, it) }).isEqualTo(oldItemsBefore)
        assertThat(env.savedGroup(newGroup)).isEqualTo(
            SavedConfirmGroup(
                newGroup, company, newTarget, bookingDate,
                start.plusDays(
                    5,
                ),
                start.plusDays(40), PaymentPlan.LUMP_SUM, editor, oldGroup,
            ),
        )
        assertThat(ids.map { env.confirmGroupIdOf(it) }).containsExactly(newGroup, newGroup, oldGroup)
        assertThat(ids.map { env.saved(it).status }).containsOnly(ReservationStatus.CONFIRMED)
        assertThat(ids.map { env.saved(it).holdExpiresAt }).containsOnly(null)
        assertThat(updated.previousGroups).isNotEmpty().containsOnly(
            BookingConfirmGroupView(oldGroup, oldTarget, today(), start, end, PaymentPlan.MONTHLY),
        )
        assertConfirmation(
            env.bookings.findDetailForAdmin(ids[0]).booking.confirmation,
            env.expectedConfirmation(newGroup, items[0], newTarget, start.plusDays(5), start.plusDays(40), bookingDate, PaymentPlan.LUMP_SUM),
        )
    }

    @Test
    fun `새 줄은 지금 줄의 값과 글자 칸을 모두 옮기고 요청의 단가와 지역만 덮으며 정류장 값을 다시 읽지 않는다`() {
        val company = UUID.randomUUID()
        val (stops, ids, _, items) = confirmedGroup(company, 3)
        stops.forEach { env.putStop(it.copy(stopName = "바뀐 ${it.stopName}", arsNo = "99999", bookable = false)) }
        val overrides = listOf(
            ConfirmOverrideCommand(ids[0], BigDecimal("222222"), "고친 지역"),
            ConfirmOverrideCommand(ids[1], null, "고친 지역만"),
        )

        val newGroup = env.bookings.updateConfirm(
            editor,
            updateOf(*ids.toTypedArray(), start = start, end = end, targetId = env.contractTarget(), items = overrides),
        ).updated().groupId

        val copied = items.map { it.toSaved(newGroup, editor) }
        assertThat(ids.map { env.currentItem(it)?.copy(updatedBy = editor) }).containsExactly(
            copied[0].copy(unitPrice = won(BigDecimal("222222")), unitPriceSource = UnitPriceSource.MANUAL, regionName = "고친 지역"),
            copied[1].copy(regionName = "고친 지역만"),
            copied[2],
        )
    }

    @Test
    fun `고친 부킹마다 확정 정보 수정 이력이 한 줄씩 남고 상태는 그대로다`() {
        val (_, ids, _, _) = confirmedGroup(UUID.randomUUID(), 3)

        env.bookings.updateConfirm(
            editor,
            updateOf(ids[0], ids[1], start = start, end = end.plusDays(1), targetId = env.contractTarget()),
        ).updated()

        listOf(ids[0], ids[1]).forEach { id ->
            val history = env.historyOf(id)
            assertThat(history.map { it.action }).containsExactly(
                BookingAction.REQUESTED,
                BookingAction.APPROVED,
                BookingAction.CONFIRMED,
                BookingAction.CONFIRM_UPDATED,
            )
            assertThat(
                history.last().fromStatus to history.last().toStatus,
            ).isEqualTo(ReservationStatus.CONFIRMED to ReservationStatus.CONFIRMED)
            assertThat(history.last().actorType to history.last().actorId).isEqualTo(BookingActorType.ADMIN to editor)
        }
        assertThat(env.historyOf(ids[2]).map { it.action })
            .containsExactly(BookingAction.REQUESTED, BookingAction.APPROVED, BookingAction.CONFIRMED)
    }

    @Test
    fun `여러 그룹에서 고른 부킹을 고치면 새 그룹 하나로 옮겨지고 앞 그룹들이 모두 돌아온다`() {
        val company = UUID.randomUUID()
        val first = confirmedGroup(company, 1)
        val second = confirmedGroup(company, 1)

        val updated = env.bookings.updateConfirm(
            editor,
            updateOf(first.ids[0], second.ids[0], start = start, end = end, targetId = env.contractTarget()),
        ).updated()

        assertThat(listOf(first.ids[0], second.ids[0]).map { env.confirmGroupIdOf(it) }).containsOnly(updated.groupId)
        assertThat(updated.previousGroups.map { it.groupId }).containsExactlyInAnyOrder(first.groupId, second.groupId)
    }

    @Test
    fun `고친 기간이 계약과 겹치면 겹친 계약을 돌려주고 아무것도 바뀌지 않는다`() {
        val company = UUID.randomUUID()
        val (stops, ids, _, _) = confirmedGroup(company, 2)
        val contractId = env.insertContractRow(stops[1], start.plusDays(20).kst(), start.plusDays(25).kst())
        val groupsBefore = env.groupsOf(company)

        val result = env.unchangedAfter(*ids.toTypedArray()) {
            env.bookings.updateConfirm(
                editor,
                updateOf(*ids.toTypedArray(), start = start, end = start.plusDays(29), targetId = env.contractTarget()),
            )
        }

        val failure = result.failures().single()
        assertThat(failure.bookingId to failure.errorCode).isEqualTo(ids[1] to ReservationResult.STOP_UNDER_CONTRACT.code)
        assertThat(failure.conflicts.map { it.contractId }).containsExactly(contractId)
        assertThat(env.groupsOf(company)).isEqualTo(groupsBefore)
    }

    @Test
    fun `확정이 아닌 가부킹 신청과 가부킹 완료와 되돌린 부킹이 섞이면 R0006이고 아무것도 바뀌지 않는다`() {
        val company = UUID.randomUUID()
        val (_, ids, _, _) = confirmedGroup(company, 2)
        val pending = env.book(company, env.stop())
        val approved = env.bookApproved(company, env.stop())
        env.bookings.revertConfirm(admin, ids[1], "되돌리기")
        val groupsBefore = env.groupsOf(company)

        val result = env.unchangedAfter(ids[0], ids[1], pending, approved) {
            env.bookings.updateConfirm(
                editor,
                updateOf(ids[0], pending, ids[1], approved, start = start, end = end, targetId = env.contractTarget()),
            )
        }

        assertThat(result.failures().map { it.bookingId to it.errorCode }).containsExactly(
            pending to ReservationResult.RESERVATION_INVALID_STATE_TRANSITION.code,
            ids[1] to ReservationResult.RESERVATION_INVALID_STATE_TRANSITION.code,
            approved to ReservationResult.RESERVATION_INVALID_STATE_TRANSITION.code,
        )
        assertThat(env.groupsOf(company)).isEqualTo(groupsBefore)
    }

    @Test
    fun `없는 부킹과 회원 예약은 R0017이다`() {
        val (_, ids, _, _) = confirmedGroup(UUID.randomUUID(), 1)
        val unknown = UUID.randomUUID()
        val member = env.reserved(UUID.randomUUID(), env.stop())

        val result = env.unchangedAfter(ids[0], member) {
            env.bookings.updateConfirm(editor, updateOf(ids[0], unknown, member, start = start, end = end, targetId = env.contractTarget()))
        }

        assertThat(result.failures().map { it.bookingId to it.errorCode }).containsExactly(
            unknown to ReservationResult.BOOKING_NOT_FOUND.code,
            member to ReservationResult.BOOKING_NOT_FOUND.code,
        )
    }

    @Test
    fun `사용 중지된 대상도 바꾸지 않으면 날짜를 고칠 수 있다`() {
        val target = env.contractTarget()
        val (_, ids, _, _) = confirmedGroup(UUID.randomUUID(), 1, target)
        env.setTargetStatus(target, ContractTargetStatus.INACTIVE)

        val updated = env.bookings.updateConfirm(
            editor,
            updateOf(ids[0], start = start.plusDays(1), end = end.plusDays(1), targetId = target),
        ).updated()

        assertThat(env.savedGroup(updated.groupId).contractTargetId).isEqualTo(target)
        assertThat(env.savedGroup(updated.groupId).contractStartDate).isEqualTo(start.plusDays(1))
    }

    @Test
    fun `다른 대상으로 바꿀 때 대상이 없으면 R0018이고 사용 중지면 R0019다`() {
        val company = UUID.randomUUID()
        val (_, ids, _, _) = confirmedGroup(company, 1)
        val inactive = env.contractTarget(status = ContractTargetStatus.INACTIVE)
        val groupsBefore = env.groupsOf(company)

        env.unchangedAfter(ids[0]) {
            assertRejected(ReservationResult.CONTRACT_TARGET_NOT_FOUND) {
                env.bookings.updateConfirm(editor, updateOf(ids[0], start = start, end = end, targetId = UUID.randomUUID()))
            }
            assertRejected(ReservationResult.CONTRACT_TARGET_INACTIVE) {
                env.bookings.updateConfirm(editor, updateOf(ids[0], start = start, end = end, targetId = inactive))
            }
        }

        assertThat(env.groupsOf(company)).isEqualTo(groupsBefore)
    }

    @Test
    fun `시작일이 지난 날이어도 고칠 수 있고 종료일이 시작일보다 앞이면 400이다`() {
        val (_, ids, _, _) = confirmedGroup(UUID.randomUUID(), 1)
        val target = env.contractTarget()

        val past = env.bookings.updateConfirm(
            editor,
            updateOf(ids[0], start = today().minusDays(10), end = today().minusDays(1), targetId = target),
        ).updated()
        val sameDay = env.bookings.updateConfirm(editor, updateOf(ids[0], start = today(), end = today(), targetId = target)).updated()

        assertThat(env.savedGroup(past.groupId).contractStartDate).isEqualTo(today().minusDays(10))
        assertThat(env.savedGroup(sameDay.groupId).previousGroupId).isEqualTo(past.groupId)
        env.unchangedAfter(ids[0]) {
            assertRejected(CommonResult.VALIDATION_FAIL) {
                env.bookings.updateConfirm(editor, updateOf(ids[0], start = today(), end = today().minusDays(1), targetId = target))
            }
        }
    }

    @Test
    fun `회사가 다른 부킹이 섞이면 R0021이고 아무것도 바뀌지 않는다`() {
        val first = confirmedGroup(UUID.randomUUID(), 1)
        val second = confirmedGroup(UUID.randomUUID(), 1)

        env.unchangedAfter(first.ids[0], second.ids[0]) {
            assertRejected(ReservationResult.BOOKING_AGENCY_MIXED) {
                env.bookings.updateConfirm(
                    editor,
                    updateOf(first.ids[0], second.ids[0], start = start, end = end, targetId = env.contractTarget()),
                )
            }
        }
    }

    @Test
    fun `부킹 목록이 비었거나 100건을 넘거나 겹치면 400이다`() {
        val (_, ids, _, _) = confirmedGroup(UUID.randomUUID(), 1)
        val id = ids[0]
        val target = env.contractTarget()
        val tooMany = (List(100) { UUID.randomUUID() } + id).toTypedArray()

        val commands = listOf(
            updateOf(start = start, end = end, targetId = target),
            updateOf(*tooMany, start = start, end = end, targetId = target),
            updateOf(id, id, start = start, end = end, targetId = target),
        )

        commands.forEach { command ->
            env.unchangedAfter(id) {
                assertRejected(CommonResult.VALIDATION_FAIL) { env.bookings.updateConfirm(editor, command) }
            }
        }
    }

    @Test
    fun `덮을 값의 부킹이 목록 밖이거나 겹치거나 단가와 지역이 맞지 않으면 400이다`() {
        val company = UUID.randomUUID()
        val (_, ids, _, _) = confirmedGroup(company, 2)
        val outside = confirmedGroup(company, 1).ids[0]
        val target = env.contractTarget()
        val overrides = listOf(
            listOf(ConfirmOverrideCommand(outside, null, "밖")),
            listOf(ConfirmOverrideCommand(ids[0], null, "하나"), ConfirmOverrideCommand(ids[0], null, "둘")),
            listOf(ConfirmOverrideCommand(ids[0], BigDecimal.ZERO, null)),
            listOf(ConfirmOverrideCommand(ids[0], BigDecimal("-1"), null)),
            listOf(ConfirmOverrideCommand(ids[0], BigDecimal("1000.5"), null)),
            listOf(ConfirmOverrideCommand(ids[0], null, "가".repeat(101))),
        )

        overrides.forEach { items ->
            env.unchangedAfter(ids[0], ids[1], outside) {
                assertRejected(CommonResult.VALIDATION_FAIL) {
                    env.bookings.updateConfirm(editor, updateOf(ids[0], ids[1], start = start, end = end, targetId = target, items = items))
                }
            }
        }
        env.bookings.updateConfirm(
            editor,
            updateOf(
                ids[0],
                start = start,
                end = end,
                targetId = target,
                items = listOf(ConfirmOverrideCommand(ids[0], BigDecimal.ONE, "가".repeat(100))),
            ),
        ).updated()
    }

    @Test
    fun `글자 칸만 고치면 그룹과 다른 값과 이력은 그대로이고 보낸 값으로 바뀌며 빠진 칸은 비운다`() {
        val (_, ids, groupId, items) = confirmedGroup(UUID.randomUUID(), 2)
        val groupBefore = env.savedGroup(groupId)
        val historyBefore = env.historyOf(ids[0])
        val otherBefore = env.currentItem(ids[1])
        val notes = ConfirmNotes("새 시안", items[0].notes.reportNote, null, "새 비고")

        val change = env.bookings.changeConfirmNotes(editor, ids[0], notes).change

        assertThat(change.copy(changedFields = emptyList())).isEqualTo(ConfirmNotesChange(ids[0], groupId, emptyList()))
        assertThat(change.changedFields).containsExactlyInAnyOrder("creativeNote", "replacementNote", "note")
        assertThat(env.confirmGroupIdOf(ids[0])).isEqualTo(groupId)
        assertThat(env.savedGroup(groupId)).isEqualTo(groupBefore)
        assertThat(env.itemsOf(ids[0])).hasSize(1)
        assertThat(env.currentItem(ids[0])).isEqualTo(items[0].toSaved(groupId, editor).copy(notes = notes))
        assertThat(env.currentItem(ids[1])).isEqualTo(otherBefore)
        assertThat(env.historyOf(ids[0])).isEqualTo(historyBefore)
        assertThat(env.saved(ids[0]).status).isEqualTo(ReservationStatus.CONFIRMED)
    }

    @Test
    fun `글자 칸을 고친 뒤 확정 정보를 고치면 고친 글자가 새 줄로 옮겨진다`() {
        val (_, ids, _, _) = confirmedGroup(UUID.randomUUID(), 1)
        val notes = ConfirmNotes(null, "새 보고", null, null)
        env.bookings.changeConfirmNotes(editor, ids[0], notes)

        val newGroup = env.bookings.updateConfirm(
            editor,
            updateOf(ids[0], start = start, end = end.plusDays(3), targetId = env.contractTarget()),
        ).updated().groupId

        assertThat(env.currentItem(ids[0])?.groupId).isEqualTo(newGroup)
        assertThat(env.currentItem(ids[0])?.notes).isEqualTo(notes)
    }

    @Test
    fun `글자 칸은 500자까지이고 넘으면 400이고 아무것도 바뀌지 않는다`() {
        val (_, ids, _, _) = confirmedGroup(UUID.randomUUID(), 1)
        val long = "가".repeat(501)
        val tooLong = listOf(
            ConfirmNotes(long, null, null, null),
            ConfirmNotes(null, long, null, null),
            ConfirmNotes(null, null, long, null),
            ConfirmNotes(null, null, null, long),
        )

        tooLong.forEach { notes ->
            env.unchangedAfter(ids[0]) {
                assertRejected(CommonResult.VALIDATION_FAIL) { env.bookings.changeConfirmNotes(editor, ids[0], notes) }
            }
        }
        val max = "가".repeat(500)
        env.bookings.changeConfirmNotes(editor, ids[0], ConfirmNotes(max, max, max, max))

        assertThat(env.currentItem(ids[0])?.notes).isEqualTo(ConfirmNotes(max, max, max, max))
    }

    @ParameterizedTest
    @EnumSource(ReservationStatus::class, names = ["PENDING", "APPROVED", "REJECTED", "CANCELLED"])
    fun `확정이 아니면 글자 칸 수정은 R0006이다`(status: ReservationStatus) {
        val company = UUID.randomUUID()
        val id = when (status) {
            ReservationStatus.PENDING -> env.book(company, env.stop())
            ReservationStatus.APPROVED -> confirmedGroup(company, 1).ids[0].also { env.bookings.revertConfirm(admin, it, "되돌리기") }
            ReservationStatus.REJECTED -> env.book(company, env.stop()).also { env.bookings.reject(admin, it, "반려") }
            else -> env.book(company, env.stop()).also { env.bookings.cancel(company, UUID.randomUUID(), it) }
        }

        env.unchangedAfter(id) {
            assertRejected(ReservationResult.RESERVATION_INVALID_STATE_TRANSITION) {
                env.bookings.changeConfirmNotes(editor, id, ConfirmNotes("시안", null, null, null))
            }
        }
    }

    @Test
    fun `없는 부킹과 회원 예약의 글자 칸 수정은 R0017이다`() {
        val member = env.reserved(UUID.randomUUID(), env.stop())

        listOf(UUID.randomUUID(), member).forEach { id ->
            assertRejected(ReservationResult.BOOKING_NOT_FOUND) { env.bookings.changeConfirmNotes(editor, id, NO_NOTES) }
        }
    }
}
