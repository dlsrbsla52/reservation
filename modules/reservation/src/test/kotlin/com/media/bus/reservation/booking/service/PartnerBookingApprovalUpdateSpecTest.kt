package com.media.bus.reservation.booking.service

import com.media.bus.common.result.type.CommonResult
import com.media.bus.reservation.booking.dto.BookingApprovalView
import com.media.bus.reservation.booking.entity.enums.BookingAction
import com.media.bus.reservation.booking.entity.enums.BookingActorType
import com.media.bus.reservation.contracttarget.entity.enums.ContractTargetStatus
import com.media.bus.reservation.reservation.dto.response.StopInfo
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.reservation.result.ReservationResult
import com.media.bus.reservation.support.*
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.*
import java.time.OffsetDateTime
import java.time.temporal.ChronoUnit
import java.util.*

/** 가부킹 완료된 부킹의 기간과 계약 대상 고치기. 앞 그룹은 두고 새 그룹으로 옮긴다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(60)
@DisplayName("파트너 부킹 승인 정보 수정")
class PartnerBookingApprovalUpdateSpecTest {

    private val env = BookingTestEnv.h2()

    private val admin = UUID.randomUUID()
    private val editor = UUID.randomUUID()
    private val start = today().plusDays(30)
    private val end = start.plusDays(9)

    @AfterAll
    fun tearDown() = env.close()

    /** 회사의 정류장 [count]곳을 신청해 한 그룹으로 승인하고 정류장, 부킹 ID, 그룹 ID를 돌려준다 */
    private fun approvedGroup(
        company: UUID,
        count: Int,
        targetId: UUID = env.contractTarget(),
    ): Triple<List<StopInfo>, List<UUID>, UUID> {
        val stops = List(count) { env.stop() }
        val ids = stops.map { env.book(company, it) }
        val groupId = env.approveAll(*ids.toTypedArray(), start = start, end = end, targetId = targetId, reason = "처음 승인", adminId = admin)

        return Triple(stops, ids, groupId)
    }

    @Test
    fun `승인한 셋 중 둘을 고치면 그 둘만 새 그룹으로 옮겨지고 앞 그룹의 값은 그대로다`() {
        val company = UUID.randomUUID()
        val oldTarget = env.contractTarget()
        val (_, ids, oldGroup) = approvedGroup(company, 3, oldTarget)
        val hold = OffsetDateTime.now(KST).plusDays(15).truncatedTo(ChronoUnit.SECONDS)
        ids.forEach { env.setHoldExpiresAt(it, hold) }
        val oldGroupBefore = env.savedGroup(oldGroup)
        val newTarget = env.contractTarget()

        val result = env.bookings.updateApproval(
            editor,
            updateOf(ids[0], ids[1], start = start.plusDays(5), end = start.plusDays(40), targetId = newTarget),
        )

        val updated = result.updated()
        val newGroup = updated.groupId
        assertThat(newGroup).isNotEqualTo(oldGroup)
        assertThat(env.savedGroup(oldGroup)).isEqualTo(oldGroupBefore)
        assertThat(env.savedGroup(newGroup).copy(reason = null))
            .isEqualTo(SavedApprovalGroup(newGroup, company, newTarget, start.plusDays(5), start.plusDays(40), editor, null, oldGroup))
        assertThat(ids.map { env.approvalGroupIdOf(it) }).containsExactly(newGroup, newGroup, oldGroup)
        assertThat(ids.map { env.saved(it).status }).containsOnly(ReservationStatus.APPROVED)
        assertThat(ids.map { env.saved(it).holdExpiresAt?.toInstant() }).containsOnly(hold.toInstant())
        assertThat(
            updated.previousGroups,
        ).isNotEmpty().containsOnly(BookingApprovalView(oldGroup, oldTarget, env.targetName(oldTarget), start, end))
        assertThat(env.bookings.findDetailForAdmin(ids[0]).booking.approval)
            .isEqualTo(BookingApprovalView(newGroup, newTarget, env.targetName(newTarget), start.plusDays(5), start.plusDays(40)))
    }

    @Test
    fun `고친 부킹마다 승인 정보 수정 이력이 한 줄씩 남고 상태는 그대로다`() {
        val (_, ids, _) = approvedGroup(UUID.randomUUID(), 3)

        env.bookings.updateApproval(
            editor,
            updateOf(ids[0], ids[1], start = start, end = end.plusDays(1), targetId = env.contractTarget()),
        ).updated()

        listOf(ids[0], ids[1]).forEach { id ->
            val history = env.historyOf(id)
            assertThat(
                history.map {
                    it.action
                },
            ).containsExactly(BookingAction.REQUESTED, BookingAction.APPROVED, BookingAction.APPROVAL_UPDATED)
            assertThat(history.last().fromStatus to history.last().toStatus).isEqualTo(ReservationStatus.APPROVED to ReservationStatus.APPROVED)
            assertThat(history.last().actorType to history.last().actorId).isEqualTo(BookingActorType.ADMIN to editor)
        }
        assertThat(env.historyOf(ids[2]).map { it.action }).containsExactly(BookingAction.REQUESTED, BookingAction.APPROVED)
    }

    @Test
    fun `여러 그룹에서 고른 부킹을 고치면 새 그룹 하나로 옮겨지고 앞 그룹들이 모두 돌아온다`() {
        val company = UUID.randomUUID()
        val (_, first, firstGroup) = approvedGroup(company, 1)
        val (_, second, secondGroup) = approvedGroup(company, 1)

        val updated = env.bookings.updateApproval(
            editor,
            updateOf(first[0], second[0], start = start, end = end, targetId = env.contractTarget()),
        ).updated()

        assertThat(listOf(first[0], second[0]).map { env.approvalGroupIdOf(it) }).containsOnly(updated.groupId)
        assertThat(updated.previousGroups.map { it.groupId }).containsExactlyInAnyOrder(firstGroup, secondGroup)
    }

    @Test
    fun `고친 기간이 계약과 겹치면 겹친 계약을 돌려주고 아무것도 바뀌지 않는다`() {
        val company = UUID.randomUUID()
        val (stops, ids, _) = approvedGroup(company, 2)
        val contractId = env.insertContractRow(stops[1], start.plusDays(20).kst(), start.plusDays(25).kst())
        val groupsBefore = env.groupsOf(company)

        val result = env.unchangedAfter(*ids.toTypedArray()) {
            env.bookings.updateApproval(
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
    fun `가부킹 신청이나 가부킹 취소가 섞이면 R0006이고 아무것도 바뀌지 않는다`() {
        val company = UUID.randomUUID()
        val (_, ids, _) = approvedGroup(company, 2)
        val pending = env.book(company, env.stop())
        env.bookings.cancelApproval(admin, ids[1], "가부킹 취소")
        val groupsBefore = env.groupsOf(company)

        val result = env.unchangedAfter(ids[0], ids[1], pending) {
            env.bookings.updateApproval(editor, updateOf(ids[0], pending, ids[1], start = start, end = end, targetId = env.contractTarget()))
        }

        assertThat(result.failures().map { it.bookingId to it.errorCode }).containsExactly(
            pending to ReservationResult.RESERVATION_INVALID_STATE_TRANSITION.code,
            ids[1] to ReservationResult.RESERVATION_INVALID_STATE_TRANSITION.code,
        )
        assertThat(env.groupsOf(company)).isEqualTo(groupsBefore)
    }

    @Test
    fun `없는 부킹과 회원 예약은 R0017이다`() {
        val (_, ids, _) = approvedGroup(UUID.randomUUID(), 1)
        val unknown = UUID.randomUUID()
        val member = env.reserved(UUID.randomUUID(), env.stop())

        val result = env.unchangedAfter(ids[0], member) {
            env.bookings.updateApproval(editor, updateOf(ids[0], unknown, member, start = start, end = end, targetId = env.contractTarget()))
        }

        assertThat(result.failures().map { it.bookingId to it.errorCode }).containsExactly(
            unknown to ReservationResult.BOOKING_NOT_FOUND.code,
            member to ReservationResult.BOOKING_NOT_FOUND.code,
        )
    }

    @Test
    fun `사용 중지된 대상도 바꾸지 않으면 날짜를 고칠 수 있다`() {
        val target = env.contractTarget()
        val (_, ids, _) = approvedGroup(UUID.randomUUID(), 1, target)
        env.setTargetStatus(target, ContractTargetStatus.INACTIVE)

        val updated = env.bookings.updateApproval(
            editor,
            updateOf(ids[0], start = start.plusDays(1), end = end.plusDays(1), targetId = target),
        ).updated()

        assertThat(env.savedGroup(updated.groupId).contractTargetId).isEqualTo(target)
        assertThat(env.savedGroup(updated.groupId).contractStartDate).isEqualTo(start.plusDays(1))
    }

    @Test
    fun `다른 대상으로 바꿀 때 대상이 없으면 R0018이고 사용 중지면 R0019다`() {
        val company = UUID.randomUUID()
        val (_, ids, _) = approvedGroup(company, 1)
        val inactive = env.contractTarget(status = ContractTargetStatus.INACTIVE)
        val groupsBefore = env.groupsOf(company)

        env.unchangedAfter(ids[0]) {
            assertRejected(ReservationResult.CONTRACT_TARGET_NOT_FOUND) {
                env.bookings.updateApproval(editor, updateOf(ids[0], start = start, end = end, targetId = UUID.randomUUID()))
            }
            assertRejected(ReservationResult.CONTRACT_TARGET_INACTIVE) {
                env.bookings.updateApproval(editor, updateOf(ids[0], start = start, end = end, targetId = inactive))
            }
        }

        assertThat(env.groupsOf(company)).isEqualTo(groupsBefore)
    }

    @Test
    fun `시작일이 지난 날이어도 고칠 수 있고 종료일이 시작일보다 앞이면 400이다`() {
        val (_, ids, _) = approvedGroup(UUID.randomUUID(), 1)
        val target = env.contractTarget()

        val past = env.bookings.updateApproval(
            editor,
            updateOf(ids[0], start = today().minusDays(10), end = today().minusDays(1), targetId = target),
        ).updated()
        val sameDay = env.bookings.updateApproval(editor, updateOf(ids[0], start = today(), end = today(), targetId = target)).updated()

        assertThat(env.savedGroup(past.groupId).contractStartDate).isEqualTo(today().minusDays(10))
        assertThat(env.savedGroup(sameDay.groupId).previousGroupId).isEqualTo(past.groupId)
        env.unchangedAfter(ids[0]) {
            assertRejected(CommonResult.VALIDATION_FAIL) {
                env.bookings.updateApproval(editor, updateOf(ids[0], start = today(), end = today().minusDays(1), targetId = target))
            }
        }
    }

    @Test
    fun `회사가 다른 부킹이 섞이면 R0021이고 아무것도 바뀌지 않는다`() {
        val (_, first, _) = approvedGroup(UUID.randomUUID(), 1)
        val (_, second, _) = approvedGroup(UUID.randomUUID(), 1)

        env.unchangedAfter(first[0], second[0]) {
            assertRejected(ReservationResult.BOOKING_AGENCY_MIXED) {
                env.bookings.updateApproval(editor, updateOf(first[0], second[0], start = start, end = end, targetId = env.contractTarget()))
            }
        }
    }

    @Test
    fun `부킹 목록이 비었거나 100건을 넘거나 겹치면 400이다`() {
        val (_, ids, _) = approvedGroup(UUID.randomUUID(), 1)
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
                assertRejected(CommonResult.VALIDATION_FAIL) { env.bookings.updateApproval(editor, command) }
            }
        }
    }
}
