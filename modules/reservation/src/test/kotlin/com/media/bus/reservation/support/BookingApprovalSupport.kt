package com.media.bus.reservation.support

import com.media.bus.reservation.booking.dto.ApprovalFailure
import com.media.bus.reservation.booking.dto.ApprovalResult
import com.media.bus.reservation.booking.dto.ApprovalUpdateResult
import com.media.bus.reservation.booking.dto.ApproveBookingsCommand
import com.media.bus.reservation.booking.dto.UpdateApprovalCommand
import com.media.bus.reservation.booking.entity.BookingApprovalGroupTable
import com.media.bus.reservation.booking.entity.PartnerBookingSettingTable
import com.media.bus.reservation.contract.entity.ContractTable
import com.media.bus.reservation.contract.entity.enums.ContractStatus
import com.media.bus.reservation.contracttarget.entity.ContractTargetTable
import com.media.bus.reservation.contracttarget.entity.enums.ContractTargetStatus
import com.media.bus.reservation.reservation.dto.response.StopInfo
import com.media.bus.reservation.reservation.entity.ReservationTable
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteAll
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

/** 저장된 승인 그룹 한 줄 */
data class SavedApprovalGroup(
    val id: UUID,
    val agencyId: UUID,
    val contractTargetId: UUID,
    val contractStartDate: LocalDate,
    val contractEndDate: LocalDate,
    val approvedBy: UUID,
    val reason: String?,
    val previousGroupId: UUID?,
)

/** 승인·미리 확인의 입력. 계약 대상을 주지 않으면 사용 중인 대상을 새로 넣는다 */
fun BookingTestEnv.approvalOf(
    vararg bookingIds: UUID,
    start: LocalDate = today().plusDays(30),
    end: LocalDate = start.plusDays(29),
    targetId: UUID = contractTarget(),
    reason: String? = null,
): ApproveBookingsCommand = ApproveBookingsCommand(bookingIds.toList(), start, end, targetId, reason)

/** 승인 정보 수정의 입력 */
fun updateOf(
    vararg bookingIds: UUID,
    start: LocalDate,
    end: LocalDate,
    targetId: UUID,
): UpdateApprovalCommand = UpdateApprovalCommand(bookingIds.toList(), start, end, targetId)

/** 승인이 건별 실패로 끝났는지 확인하고 실패 목록을 돌려준다 */
fun ApprovalResult.failures(): List<ApprovalFailure> {
    assertThat(this).isInstanceOf(ApprovalResult.Rejected::class.java)

    return (this as ApprovalResult.Rejected).failures
}

/** 실패한 부킹과 코드를 요청 순서로 돌려준다 */
fun ApprovalResult.failedCodes(): List<Pair<UUID, String>> = failures().map { it.bookingId to it.errorCode }

/** 승인 정보 수정이 건별 실패로 끝났는지 확인하고 실패 목록을 돌려준다 */
fun ApprovalUpdateResult.failures(): List<ApprovalFailure> {
    assertThat(this).isInstanceOf(ApprovalUpdateResult.Rejected::class.java)

    return (this as ApprovalUpdateResult.Rejected).failures
}

/** 승인 정보 수정이 성공했는지 확인하고 결과를 돌려준다 */
fun ApprovalUpdateResult.updated(): ApprovalUpdateResult.Updated {
    assertThat(this).isInstanceOf(ApprovalUpdateResult.Updated::class.java)

    return this as ApprovalUpdateResult.Updated
}

/** 미리 확인이 저장 없이 통과했는지 확인한다 */
fun ApprovalResult.assertCheckPassed() {
    assertThat(this).isEqualTo(ApprovalResult.Approved(null))
}

/** 승인이 성공했는지 확인하고 그룹 ID를 돌려준다 */
fun ApprovalResult.approvedGroupId(): UUID {
    assertThat(this).isInstanceOf(ApprovalResult.Approved::class.java)
    val groupId = (this as ApprovalResult.Approved).groupId
    assertThat(groupId).isNotNull()

    return checkNotNull(groupId)
}

/** 부킹이 지금 속한 승인 그룹 */
fun BookingTestEnv.approvalGroupIdOf(bookingId: UUID): UUID? =
    tx { ReservationTable.selectAll().where { ReservationTable.id eq bookingId }.map { it[ReservationTable.approvalGroupId] } }.single()

fun BookingTestEnv.savedGroup(groupId: UUID): SavedApprovalGroup =
    tx { BookingApprovalGroupTable.selectAll().where { BookingApprovalGroupTable.id eq groupId }.single().toGroup() }

/** 회사의 승인 그룹 전부 */
fun BookingTestEnv.groupsOf(agencyId: UUID): List<SavedApprovalGroup> =
    tx { BookingApprovalGroupTable.selectAll().where { BookingApprovalGroupTable.agencyId eq agencyId }.map { it.toGroup() } }

/** 승인 그룹의 기간을 바로 바꾼다. 종료일이 지난 그룹을 준비할 때 쓴다 */
fun BookingTestEnv.setGroupPeriod(
    groupId: UUID,
    start: LocalDate,
    end: LocalDate,
): Int = tx {
    BookingApprovalGroupTable.update({ BookingApprovalGroupTable.id eq groupId }) {
        it[contractStartDate] = start
        it[contractEndDate] = end
    }
}

fun BookingTestEnv.setTargetStatus(targetId: UUID, status: ContractTargetStatus): Int =
    tx { ContractTargetTable.update({ ContractTargetTable.id eq targetId }) { it[this.status] = status } }

fun BookingTestEnv.targetName(targetId: UUID): String =
    tx { ContractTargetTable.selectAll().where { ContractTargetTable.id eq targetId }.single()[ContractTargetTable.name] }

/** 설정 행을 지워 한 번도 저장하지 않은 상태로 만든다 */
fun BookingTestEnv.clearSetting(): Int = tx { PartnerBookingSettingTable.deleteAll() }

/** 계약을 바로 넣고 ID를 돌려준다. 기간은 시작을 포함하고 끝을 포함하지 않는다 */
fun BookingTestEnv.insertContractRow(
    stop: StopInfo,
    start: OffsetDateTime,
    end: OffsetDateTime,
    status: ContractStatus = ContractStatus.ACTIVE,
    memberId: UUID? = null,
    name: String = "테스트 계약",
): UUID {
    val contractId = UUID.randomUUID()
    tx {
        ContractTable.insert {
            it[id] = contractId
            it[stopId] = stop.id
            it[this.memberId] = memberId
            it[contractName] = name
            it[this.status] = status
            it[contractStartDate] = start
            it[contractEndDate] = end
        }
    }

    return contractId
}

/** [block] 앞뒤로 부킹, 이력, 승인 그룹이 그대로인지 확인하고 결과를 돌려준다 */
fun <T> BookingTestEnv.unchangedAfter(vararg bookingIds: UUID, block: () -> T): T {
    val before = bookingIds.map { snapshot(it) }
    val result = block()

    assertThat(bookingIds.map { snapshot(it) }).isEqualTo(before)

    return result
}

private fun BookingTestEnv.snapshot(bookingId: UUID): Triple<SavedBooking, List<SavedHistory>, UUID?> =
    Triple(saved(bookingId), historyOf(bookingId), approvalGroupIdOf(bookingId))

private fun ResultRow.toGroup() = SavedApprovalGroup(
    id = this[BookingApprovalGroupTable.id].value,
    agencyId = this[BookingApprovalGroupTable.agencyId],
    contractTargetId = this[BookingApprovalGroupTable.contractTargetId],
    contractStartDate = this[BookingApprovalGroupTable.contractStartDate],
    contractEndDate = this[BookingApprovalGroupTable.contractEndDate],
    approvedBy = this[BookingApprovalGroupTable.approvedBy],
    reason = this[BookingApprovalGroupTable.reason],
    previousGroupId = this[BookingApprovalGroupTable.previousGroupId],
)
