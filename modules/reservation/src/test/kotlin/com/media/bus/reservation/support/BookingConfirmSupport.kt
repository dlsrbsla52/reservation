package com.media.bus.reservation.support

import com.media.bus.reservation.booking.dto.BookingConfirmationView
import com.media.bus.reservation.booking.dto.ConfirmBookingsCommand
import com.media.bus.reservation.booking.dto.ConfirmFailure
import com.media.bus.reservation.booking.dto.ConfirmItemCommand
import com.media.bus.reservation.booking.dto.ConfirmNotes
import com.media.bus.reservation.booking.dto.ConfirmOverrideCommand
import com.media.bus.reservation.booking.dto.ConfirmResult
import com.media.bus.reservation.booking.dto.ConfirmTerms
import com.media.bus.reservation.booking.dto.ConfirmUpdateResult
import com.media.bus.reservation.booking.dto.UpdateConfirmCommand
import com.media.bus.reservation.booking.entity.BookingConfirmGroupTable
import com.media.bus.reservation.booking.entity.BookingConfirmItemTable
import com.media.bus.reservation.booking.entity.PartnerBookingSettingTable
import com.media.bus.reservation.booking.entity.enums.UnitPriceSource
import com.media.bus.reservation.contract.entity.ContractTable
import com.media.bus.reservation.contract.entity.enums.ContractStatus
import com.media.bus.reservation.contract.pricing.PaymentPlan
import com.media.bus.reservation.contracttarget.entity.ContractTargetTable
import com.media.bus.reservation.contracttarget.entity.enums.ContractTargetStatus
import com.media.bus.reservation.reservation.dto.response.StopInfo
import com.media.bus.reservation.reservation.entity.ReservationTable
import com.media.bus.reservation.reservation.entity.enums.BookingChannel
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteAll
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.math.BigDecimal
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

const val TEST_GRADE = "A"

val TEST_UNIT_PRICE: BigDecimal = BigDecimal("111111")

val NO_NOTES = ConfirmNotes(null, null, null, null)

/** 저장된 확정 그룹 한 줄 */
data class SavedConfirmGroup(
    val id: UUID,
    val agencyId: UUID,
    val contractTargetId: UUID,
    val bookingDate: LocalDate,
    val contractStartDate: LocalDate,
    val contractEndDate: LocalDate,
    val paymentType: PaymentPlan,
    val confirmedBy: UUID,
    val previousGroupId: UUID?,
)

/** 저장된 확정 줄 한 줄. 단가는 소수 둘째 자리로 맞춰 둔다 */
data class SavedConfirmItem(
    val groupId: UUID,
    val reservationId: UUID,
    val standardStopId: String,
    val arsNo: String?,
    val stopName: String,
    val grade: String,
    val unitPrice: BigDecimal,
    val unitPriceSource: UnitPriceSource,
    val regionName: String?,
    val notes: ConfirmNotes,
    val updatedBy: UUID,
)

/** 금액을 저장된 자릿수(소수 둘째 자리)로 맞춘다 */
fun won(amount: BigDecimal): BigDecimal = amount.setScale(2)

/** 이 값이 그대로 저장됐을 때의 확정 줄 */
fun ConfirmItemCommand.toSaved(groupId: UUID, updatedBy: UUID) = SavedConfirmItem(
    groupId = groupId,
    reservationId = bookingId,
    standardStopId = checkNotNull(standardStopId),
    arsNo = arsNo,
    stopName = checkNotNull(stopName),
    grade = checkNotNull(grade),
    unitPrice = won(checkNotNull(unitPrice)),
    unitPriceSource = checkNotNull(unitPriceSource),
    regionName = regionName,
    notes = notes,
    updatedBy = updatedBy,
)

/** 부킹의 정류장. 없는 부킹과 회원 예약은 iam이 정류장 값을 채우지 못하므로 null이다 */
fun BookingTestEnv.partnerStopOf(bookingId: UUID): StopInfo? = tx {
    ReservationTable.selectAll()
        .where { (ReservationTable.id eq bookingId) and (ReservationTable.channel eq BookingChannel.PARTNER) }
        .map { it[ReservationTable.stopId] }
}.singleOrNull()?.let(::stopInfo)

/** iam이 채워 넘기는 부킹 한 건의 확정 값. 정류장을 모르면 정류장 값·등급·단가가 모두 비어 있다 */
fun BookingTestEnv.itemOf(
    bookingId: UUID,
    grade: String? = TEST_GRADE,
    unitPrice: BigDecimal? = TEST_UNIT_PRICE,
    unitPriceSource: UnitPriceSource? = UnitPriceSource.GRADE,
    regionName: String? = null,
    notes: ConfirmNotes = NO_NOTES,
): ConfirmItemCommand {
    val stop = partnerStopOf(bookingId)

    return ConfirmItemCommand(
        bookingId = bookingId,
        standardStopId = stop?.stopId,
        arsNo = stop?.arsNo,
        stopName = stop?.stopName,
        grade = grade.takeIf { stop != null },
        unitPrice = unitPrice.takeIf { stop != null },
        unitPriceSource = unitPriceSource.takeIf { stop != null && unitPrice != null },
        regionName = regionName,
        notes = notes,
    )
}

/** 확정·미리 확인의 입력. 계약 대상을 주지 않으면 사용 중인 대상을 새로 넣고, items를 주지 않으면 부킹마다 더미 등급과 단가를 채운다 */
fun BookingTestEnv.confirmOf(
    vararg bookingIds: UUID,
    start: LocalDate = today().plusDays(30),
    end: LocalDate = start.plusDays(29),
    targetId: UUID = contractTarget(),
    bookingDate: LocalDate = today(),
    paymentType: PaymentPlan = PaymentPlan.MONTHLY,
    items: List<ConfirmItemCommand> = bookingIds.map { itemOf(it) },
): ConfirmBookingsCommand =
    ConfirmBookingsCommand(bookingIds.toList(), ConfirmTerms(targetId, bookingDate, start, end, paymentType), items)

/** 확정 정보 수정의 입력. items를 주지 않으면 단가와 지역을 덮지 않는다 */
fun updateOf(
    vararg bookingIds: UUID,
    start: LocalDate,
    end: LocalDate,
    targetId: UUID,
    bookingDate: LocalDate = today(),
    paymentType: PaymentPlan = PaymentPlan.MONTHLY,
    items: List<ConfirmOverrideCommand> = emptyList(),
): UpdateConfirmCommand =
    UpdateConfirmCommand(bookingIds.toList(), ConfirmTerms(targetId, bookingDate, start, end, paymentType), items)

/** 성공해야 하는 확정. 모두 한 그룹으로 확정하고 그룹 ID를 돌려준다 */
fun BookingTestEnv.confirmAll(
    vararg bookingIds: UUID,
    start: LocalDate = today().plusDays(30),
    end: LocalDate = start.plusDays(29),
    targetId: UUID = contractTarget(),
    bookingDate: LocalDate = today(),
    paymentType: PaymentPlan = PaymentPlan.MONTHLY,
    adminId: UUID = UUID.randomUUID(),
    items: List<ConfirmItemCommand> = bookingIds.map { itemOf(it) },
): UUID {
    val command = confirmOf(
        *bookingIds,
        start = start,
        end = end,
        targetId = targetId,
        bookingDate = bookingDate,
        paymentType = paymentType,
        items = items,
    )
    val result = bookings.confirm(adminId, command)
    check(result is ConfirmResult.Confirmed) { "확정하지 못했다: $result" }

    return checkNotNull(result.groupId) { "확정 그룹이 없다" }
}

/** 신청하고 승인한 뒤 확정까지 한다 */
fun BookingTestEnv.bookConfirmed(
    agencyId: UUID,
    stop: StopInfo,
    startDate: LocalDate = today().plusDays(30),
): UUID = bookApproved(agencyId, stop, startDate).also { confirmAll(it) }

/** 확정이 건별 실패로 끝났는지 확인하고 실패 목록을 돌려준다 */
fun ConfirmResult.failures(): List<ConfirmFailure> {
    assertThat(this).isInstanceOf(ConfirmResult.Rejected::class.java)

    return (this as ConfirmResult.Rejected).failures
}

/** 실패한 부킹과 코드를 요청 순서로 돌려준다 */
fun ConfirmResult.failedCodes(): List<Pair<UUID, String>> = failures().map { it.bookingId to it.errorCode }

/** 확정 정보 수정이 건별 실패로 끝났는지 확인하고 실패 목록을 돌려준다 */
fun ConfirmUpdateResult.failures(): List<ConfirmFailure> {
    assertThat(this).isInstanceOf(ConfirmUpdateResult.Rejected::class.java)

    return (this as ConfirmUpdateResult.Rejected).failures
}

/** 확정 정보 수정이 성공했는지 확인하고 결과를 돌려준다 */
fun ConfirmUpdateResult.updated(): ConfirmUpdateResult.Updated {
    assertThat(this).isInstanceOf(ConfirmUpdateResult.Updated::class.java)

    return this as ConfirmUpdateResult.Updated
}

/** 미리 확인이 저장 없이 통과했는지 확인한다 */
fun ConfirmResult.assertCheckPassed() {
    assertThat(this).isEqualTo(ConfirmResult.Confirmed(null))
}

/** 확정이 성공했는지 확인하고 그룹 ID를 돌려준다 */
fun ConfirmResult.confirmedGroupId(): UUID {
    assertThat(this).isInstanceOf(ConfirmResult.Confirmed::class.java)
    val groupId = (this as ConfirmResult.Confirmed).groupId
    assertThat(groupId).isNotNull()

    return checkNotNull(groupId)
}

/** 확정 정보가 같은지 본다. 단가는 자릿수와 상관없이 값으로 비교한다 */
fun assertConfirmation(actual: Any?, expected: Any?) {
    assertThat(actual)
        .usingRecursiveComparison()
        .withComparatorForType(Comparator<BigDecimal> { a, b -> a.compareTo(b) }, BigDecimal::class.java)
        .isEqualTo(expected)
}

/** 확정한 때의 값으로 기대하는 확정 정보 */
fun BookingTestEnv.expectedConfirmation(
    groupId: UUID,
    item: ConfirmItemCommand,
    targetId: UUID,
    start: LocalDate,
    end: LocalDate,
    bookingDate: LocalDate = today(),
    paymentType: PaymentPlan = PaymentPlan.MONTHLY,
): BookingConfirmationView = BookingConfirmationView(
    groupId = groupId,
    contractTargetId = targetId,
    contractTargetName = targetName(targetId),
    bookingDate = bookingDate,
    contractStartDate = start,
    contractEndDate = end,
    paymentType = paymentType,
    standardStopId = checkNotNull(item.standardStopId),
    arsNo = item.arsNo,
    stopName = checkNotNull(item.stopName),
    grade = checkNotNull(item.grade),
    unitPrice = checkNotNull(item.unitPrice),
    unitPriceSource = checkNotNull(item.unitPriceSource),
    regionName = item.regionName,
    notes = item.notes,
)

/** 부킹이 지금 속한 확정 그룹 */
fun BookingTestEnv.confirmGroupIdOf(bookingId: UUID): UUID? =
    tx { ReservationTable.selectAll().where { ReservationTable.id eq bookingId }.map { it[ReservationTable.confirmGroupId] } }.single()

fun BookingTestEnv.savedGroup(groupId: UUID): SavedConfirmGroup =
    tx { BookingConfirmGroupTable.selectAll().where { BookingConfirmGroupTable.id eq groupId }.single().toGroup() }

/** 회사의 확정 그룹 전부 */
fun BookingTestEnv.groupsOf(agencyId: UUID): List<SavedConfirmGroup> =
    tx { BookingConfirmGroupTable.selectAll().where { BookingConfirmGroupTable.agencyId eq agencyId }.map { it.toGroup() } }

/** 부킹의 확정 줄 전부(앞 그룹의 줄 포함) */
fun BookingTestEnv.itemsOf(bookingId: UUID): List<SavedConfirmItem> = tx {
    BookingConfirmItemTable.selectAll().where { BookingConfirmItemTable.reservationId eq bookingId }.map { it.toItem() }
}.sortedBy { it.groupId }

/** 그룹 안 부킹의 확정 줄 */
fun BookingTestEnv.savedItem(groupId: UUID, bookingId: UUID): SavedConfirmItem? = itemsOf(bookingId).singleOrNull { it.groupId == groupId }

/** 부킹이 지금 속한 그룹의 확정 줄 */
fun BookingTestEnv.currentItem(bookingId: UUID): SavedConfirmItem? = confirmGroupIdOf(bookingId)?.let { savedItem(it, bookingId) }

/** 확정 그룹의 기간을 바로 바꾼다. 종료일이 지난 그룹을 준비할 때 쓴다 */
fun BookingTestEnv.setGroupPeriod(
    groupId: UUID,
    start: LocalDate,
    end: LocalDate,
): Int = tx {
    BookingConfirmGroupTable.update({ BookingConfirmGroupTable.id eq groupId }) {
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
): UUID = tx {
    ContractTable.insertAndGetId {
        it[id] = UUID.randomUUID()
        it[stopId] = stop.id
        it[this.memberId] = memberId
        it[contractName] = name
        it[this.status] = status
        it[contractStartDate] = start
        it[contractEndDate] = end
    }.value
}

/** [block] 앞뒤로 부킹, 이력, 확정 그룹, 확정 줄이 그대로인지 확인하고 결과를 돌려준다 */
fun <T> BookingTestEnv.unchangedAfter(vararg bookingIds: UUID, block: () -> T): T {
    val before = bookingIds.map { snapshot(it) }
    val result = block()

    assertThat(bookingIds.map { snapshot(it) }).isEqualTo(before)

    return result
}

private data class BookingSnapshot(
    val booking: SavedBooking,
    val history: List<SavedHistory>,
    val confirmGroupId: UUID?,
    val items: List<SavedConfirmItem>,
)

private fun BookingTestEnv.snapshot(bookingId: UUID) =
    BookingSnapshot(saved(bookingId), historyOf(bookingId), confirmGroupIdOf(bookingId), itemsOf(bookingId))

private fun ResultRow.toGroup() = SavedConfirmGroup(
    id = this[BookingConfirmGroupTable.id].value,
    agencyId = this[BookingConfirmGroupTable.agencyId],
    contractTargetId = this[BookingConfirmGroupTable.contractTargetId],
    bookingDate = this[BookingConfirmGroupTable.bookingDate],
    contractStartDate = this[BookingConfirmGroupTable.contractStartDate],
    contractEndDate = this[BookingConfirmGroupTable.contractEndDate],
    paymentType = this[BookingConfirmGroupTable.paymentType],
    confirmedBy = this[BookingConfirmGroupTable.confirmedBy],
    previousGroupId = this[BookingConfirmGroupTable.previousGroupId],
)

private fun ResultRow.toItem() = SavedConfirmItem(
    groupId = this[BookingConfirmItemTable.groupId].value,
    reservationId = this[BookingConfirmItemTable.reservationId].value,
    standardStopId = this[BookingConfirmItemTable.standardStopId],
    arsNo = this[BookingConfirmItemTable.arsNo],
    stopName = this[BookingConfirmItemTable.stopName],
    grade = this[BookingConfirmItemTable.grade],
    unitPrice = won(this[BookingConfirmItemTable.unitPrice]),
    unitPriceSource = this[BookingConfirmItemTable.unitPriceSource],
    regionName = this[BookingConfirmItemTable.regionName],
    notes = ConfirmNotes(
        creativeNote = this[BookingConfirmItemTable.creativeNote],
        reportNote = this[BookingConfirmItemTable.reportNote],
        replacementNote = this[BookingConfirmItemTable.replacementNote],
        note = this[BookingConfirmItemTable.note],
    ),
    updatedBy = this[BookingConfirmItemTable.updatedBy],
)
