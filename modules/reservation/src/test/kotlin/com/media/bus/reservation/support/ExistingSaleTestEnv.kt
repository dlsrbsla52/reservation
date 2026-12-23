package com.media.bus.reservation.support

import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.reservation.booking.dto.CreatePartnerBookingCommand
import com.media.bus.reservation.booking.dto.PartnerBookingItem
import com.media.bus.reservation.booking.entity.BookingConfirmGroupTable
import com.media.bus.reservation.booking.entity.BookingConfirmItemTable
import com.media.bus.reservation.booking.entity.BookingLockTable
import com.media.bus.reservation.booking.entity.PartnerBookingSettingTable
import com.media.bus.reservation.booking.entity.ReservationHistoryTable
import com.media.bus.reservation.booking.lock.BookingLockPreparer
import com.media.bus.reservation.booking.lock.BookingLockRepository
import com.media.bus.reservation.booking.service.PartnerBookingFacade
import com.media.bus.reservation.contract.dto.request.CreateContractRequest
import com.media.bus.reservation.contract.dto.request.ExistingSaleRow
import com.media.bus.reservation.contract.entity.ContractDetailTable
import com.media.bus.reservation.contract.entity.ContractTable
import com.media.bus.reservation.contract.entity.enums.ContractOrigin
import com.media.bus.reservation.contract.entity.enums.ContractStatus
import com.media.bus.reservation.contract.entity.enums.PaymentCycle
import com.media.bus.reservation.contract.entity.enums.PaymentMethod
import com.media.bus.reservation.contract.entity.enums.PaymentStatus
import com.media.bus.reservation.contract.service.ExistingSaleImportFacade
import com.media.bus.reservation.contract.service.InternalContractFacade
import com.media.bus.reservation.contracttarget.entity.ContractTargetTable
import com.media.bus.reservation.reservation.dto.request.CreateStopReservationRequest
import com.media.bus.reservation.reservation.dto.response.CreateReservationResponse
import com.media.bus.reservation.reservation.dto.response.StopInfo
import com.media.bus.reservation.reservation.entity.ReservationConsultationTable
import com.media.bus.reservation.reservation.entity.ReservationTable
import com.media.bus.reservation.reservation.entity.enums.BookingChannel
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.reservation.port.StopLookupPort
import com.media.bus.reservation.reservation.service.ReservationFacade
import io.mockk.every
import io.mockk.mockk
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.math.BigDecimal
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.sql.DataSource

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

/** 기존 판매분 넣기 테스트 환경. 정류장 포트와 Redis만 메모리로 대신하고 서비스, 저장소, 트랜잭션은 실제 것을 쓴다 */
class ExistingSaleTestEnv(
    dataSource: DataSource,
) : AutoCloseable {

    val redis = InMemoryHoldGate()
    private val stops = ConcurrentHashMap<UUID, StopInfo>()
    private val stopLookupPort = mockk<StopLookupPort>().also { port ->
        every { port.getStopByPk(any()) } answers { firstArg<Set<UUID>>().mapNotNull(stops::get) }
        every { port.getStopsByPks(any()) } answers { firstArg<Collection<UUID>>().mapNotNull(stops::get) }
    }
    private val context = reservationTestContext(dataSource, stopLookupPort, redis.gate)
    private val transactionTemplate = TransactionTemplate(context.getBean(PlatformTransactionManager::class.java))

    val existingSales: ExistingSaleImportFacade get() = context.getBean(ExistingSaleImportFacade::class.java)
    val contracts: InternalContractFacade get() = context.getBean(InternalContractFacade::class.java)
    val lockPreparer: BookingLockPreparer get() = context.getBean(BookingLockPreparer::class.java)
    val locks: BookingLockRepository get() = context.getBean(BookingLockRepository::class.java)

    override fun close() = context.close()

    /** 서비스와 같은 트랜잭션 매니저로 [block]을 트랜잭션 하나에서 실행한다 */
    fun <T : Any> tx(block: () -> T): T = checkNotNull(transactionTemplate.execute { block() })

    /** 부킹할 수 있는 새 정류장을 만든다 */
    fun stop(): StopInfo {
        val number = SEQUENCE.incrementAndGet()
        val stop = StopInfo(
            id = UUID.randomUUID(),
            stopId = "${900_000_000 + number}",
            stopName = "테스트 정류장 $number",
            arsNo = "${90_000 + number % 10_000}",
            bookable = true,
        )
        stops[stop.id] = stop

        return stop
    }

    /** 관리자가 직접 등록하는 일반 계약 요청. 시작일 0시부터 종료일 0시까지다 */
    fun contractRequest(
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
    fun row(stop: StopInfo, endDate: LocalDate): ExistingSaleRow = ExistingSaleRow(stop.id, stop.stopName, endDate)

    /** 일반 회원으로 예약하고 그 결과를 돌려준다 */
    fun reserve(stop: StopInfo, startDate: LocalDate): CreateReservationResponse.Item =
        context.getBean(ReservationFacade::class.java).createReservation(
            MemberPrincipal(UUID.randomUUID(), MemberType.MEMBER, true, emptySet(), LoginSite.USER),
            CreateStopReservationRequest(setOf(stop.id), OffsetDateTime.now(KST), startDate),
        ).results.single()

    /** 새 파트너 회사로 정류장 한 곳을 신청하고 그 결과를 돌려준다 */
    fun applyPartner(stop: StopInfo, startDate: LocalDate): PartnerBookingItem =
        context.getBean(PartnerBookingFacade::class.java).create(
            CreatePartnerBookingCommand(
                agencyId = UUID.randomUUID(),
                requesterId = UUID.randomUUID(),
                stopIds = listOf(stop.id),
                desiredStartDate = startDate,
                contractMonths = 1,
                advertiserName = "테스트병원",
                contactName = "테스트담당",
                contactPhone = "010-0000-0000",
                contactEmail = "contact@example.com",
                memo = null,
            ),
        ).items.single()

    /** 계약을 바로 넣는다. 기간은 시작을 포함하고 끝을 포함하지 않는다 */
    fun insertContract(
        stop: StopInfo,
        start: OffsetDateTime,
        end: OffsetDateTime,
        status: ContractStatus = ContractStatus.ACTIVE,
    ): UUID = tx {
        val id = UUID.randomUUID()
        ContractTable.insert {
            it[this.id] = id
            it[stopId] = stop.id
            it[contractName] = "테스트 계약"
            it[this.status] = status
            it[contractStartDate] = start
            it[contractEndDate] = end
        }
        id
    }

    /** 회원 예약이나 파트너 부킹 한 줄을 바로 넣는다 */
    fun insertBooking(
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

    fun bookingStatus(id: UUID): ReservationStatus =
        tx { ReservationTable.selectAll().where { ReservationTable.id eq id }.single()[ReservationTable.status] }

    /** 정류장에 저장된 회원 예약과 파트너 부킹의 상태 */
    fun bookingStatusesOn(stop: StopInfo): List<ReservationStatus> =
        tx { ReservationTable.selectAll().where { ReservationTable.stopId eq stop.id }.map { it[ReservationTable.status] } }

    /** 정류장에 저장된 모든 계약 */
    fun contractsOn(stop: StopInfo): List<SavedContract> = tx {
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
    fun contractRowCounts(): Pair<Long, Long> = tx { ContractTable.selectAll().count() to ContractDetailTable.selectAll().count() }

    companion object {

        private val SEQUENCE = AtomicInteger()

        /** 빈 H2에 예약 모듈의 테이블을 만들어 띄운다 */
        fun h2(): ExistingSaleTestEnv {
            val name = "existing_sale_${UUID.randomUUID().toString().take(8)}"
            val env = ExistingSaleTestEnv(DriverManagerDataSource("jdbc:h2:mem:$name;MODE=PostgreSQL;DB_CLOSE_DELAY=-1"))
            env.tx {
                TransactionManager.current().exec("CREATE SCHEMA IF NOT EXISTS reservation")
                SchemaUtils.create(
                    ReservationTable,
                    ReservationConsultationTable,
                    ReservationHistoryTable,
                    BookingLockTable,
                    ContractTable,
                    ContractDetailTable,
                    PartnerBookingSettingTable,
                    BookingConfirmGroupTable,
                    BookingConfirmItemTable,
                    ContractTargetTable,
                )
            }

            return env
        }
    }
}
