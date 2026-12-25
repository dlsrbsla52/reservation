package com.media.bus.reservation.support

import com.media.bus.reservation.booking.dto.PartnerBookingItem
import com.media.bus.reservation.contract.dto.request.CreateContractRequest
import com.media.bus.reservation.contract.dto.request.ExistingSaleRow
import com.media.bus.reservation.contract.entity.ContractDetailTable
import com.media.bus.reservation.contract.entity.ContractTable
import com.media.bus.reservation.contract.entity.enums.ContractOrigin
import com.media.bus.reservation.contract.entity.enums.ContractStatus
import com.media.bus.reservation.contract.entity.enums.PaymentCycle
import com.media.bus.reservation.contract.entity.enums.PaymentMethod
import com.media.bus.reservation.contract.entity.enums.PaymentStatus
import com.media.bus.reservation.reservation.dto.response.CreateReservationResponse
import com.media.bus.reservation.reservation.dto.response.StopInfo
import com.media.bus.reservation.reservation.entity.ReservationTable
import com.media.bus.reservation.reservation.entity.enums.BookingChannel
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.selectAll
import java.math.BigDecimal
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

/** 저장된 계약과 그 계약 상세 한 줄 */
data class SavedContract(
    val id: UUID,
    val stopId: UUID,
    val slotNo: Short,
    val memberId: UUID?,
    val managerId: UUID?,
    val contractName: String,
    val status: ContractStatus,
    val start: OffsetDateTime,
    val end: OffsetDateTime,
    val origin: ContractOrigin,
    val totalAmount: BigDecimal?,
    val paymentCycle: PaymentCycle?,
    val paymentMethod: PaymentMethod?,
    val paymentStatus: PaymentStatus?,
    val paidAmount: BigDecimal?,
)

/** 관리자가 직접 등록하는 일반 계약 요청. 시작일 0시부터 종료일 0시까지다 */
fun BookingTestEnv.contractRequest(
    stop: StopInfo,
    startDate: LocalDate,
    endDate: LocalDate,
): CreateContractRequest = CreateContractRequest(
    stopId = stop.id,
    contractName = "테스트 계약",
    totalAmount = BigDecimal("1000"),
    payAmount = null,
    paymentCycle = PaymentCycle.MONTHLY,
    paymentMethod = PaymentMethod.BANK_TRANSFER,
    memberId = null,
    note = null,
    contractStartDate = startDate.kst(),
    contractEndDate = endDate.kst(),
)

/** 정류장이 정해진 판매분 한 줄 */
fun BookingTestEnv.row(stop: StopInfo, endDate: LocalDate): ExistingSaleRow = ExistingSaleRow(stop.id, stop.stopName, endDate)

/** 새 일반 회원으로 예약하고 그 결과를 돌려준다 */
fun BookingTestEnv.reserve(stop: StopInfo, startDate: LocalDate): CreateReservationResponse.Item = reserve(UUID.randomUUID(), stop, startDate)

/** 새 파트너 회사로 정류장 한 곳을 신청하고 그 결과를 돌려준다 */
fun BookingTestEnv.applyPartner(stop: StopInfo, startDate: LocalDate): PartnerBookingItem = applyOne(UUID.randomUUID(), stop, startDate)

/** 회원 예약이나 파트너 부킹 한 줄을 바로 넣는다 */
fun BookingTestEnv.insertBooking(
    stop: StopInfo,
    status: ReservationStatus,
    channel: BookingChannel,
): UUID = tx {
    val partner = channel == BookingChannel.PARTNER
    ReservationTable.insertAndGetId {
        it[memberId] = UUID.randomUUID()
        it[stopId] = stop.id
        it[this.status] = status
        it[holdExpiresAt] = OffsetDateTime.now(KST).plusDays(7)
        it[consultationRequestedAt] = OffsetDateTime.now(KST)
        it[desiredContractStartDate] = today().plusDays(30)
        it[this.channel] = channel
        it[agencyId] = UUID.randomUUID().takeIf { partner }
        it[bookingGroupId] = UUID.randomUUID().takeIf { partner }
        it[stopName] = stop.stopName
        it[arsNo] = stop.arsNo
    }.value
}

fun BookingTestEnv.bookingStatus(id: UUID): ReservationStatus = saved(id).status

/** 정류장에 저장된 회원 예약과 파트너 부킹의 상태 */
fun BookingTestEnv.bookingStatusesOn(stop: StopInfo): List<ReservationStatus> = savedOn(stop).map { it.status }

/** 정류장에 저장된 모든 계약 */
fun BookingTestEnv.contractsOn(stop: StopInfo): List<SavedContract> = tx {
    ContractTable.selectAll().where { ContractTable.stopId eq stop.id }.map { row ->
        val id = row[ContractTable.id].value
        val detail = ContractDetailTable.selectAll().where { ContractDetailTable.contractId eq id }.singleOrNull()
        SavedContract(
            id = id,
            stopId = row[ContractTable.stopId],
            slotNo = row[ContractTable.slotNo],
            memberId = row[ContractTable.memberId],
            managerId = row[ContractTable.managerId],
            contractName = row[ContractTable.contractName],
            status = row[ContractTable.status],
            start = row[ContractTable.contractStartDate],
            end = row[ContractTable.contractEndDate],
            origin = row[ContractTable.origin],
            totalAmount = detail?.get(ContractDetailTable.totalAmount),
            paymentCycle = detail?.get(ContractDetailTable.paymentCycle),
            paymentMethod = detail?.get(ContractDetailTable.paymentMethod),
            paymentStatus = detail?.get(ContractDetailTable.paymentStatus),
            paidAmount = detail?.get(ContractDetailTable.paidAmount),
        )
    }
}

/** 계약과 계약 상세의 전체 행 수 */
fun BookingTestEnv.contractRowCounts(): Pair<Long, Long> =
    tx { ContractTable.selectAll().count() to ContractDetailTable.selectAll().count() }
