package com.media.bus.reservation.support

import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.reservation.booking.dto.CreatePartnerBookingCommand
import com.media.bus.reservation.booking.dto.PartnerBookingBatch
import com.media.bus.reservation.booking.dto.PartnerBookingItem
import com.media.bus.reservation.booking.entity.BookingConfirmGroupTable
import com.media.bus.reservation.booking.entity.BookingConfirmItemTable
import com.media.bus.reservation.booking.entity.BookingLockTable
import com.media.bus.reservation.booking.entity.PartnerBookingSettingTable
import com.media.bus.reservation.booking.entity.ReservationHistoryTable
import com.media.bus.reservation.booking.entity.enums.BookingAction
import com.media.bus.reservation.booking.entity.enums.BookingActorType
import com.media.bus.reservation.booking.lock.BookingLockPreparer
import com.media.bus.reservation.booking.lock.BookingLockRepository
import com.media.bus.reservation.booking.service.PartnerBookingFacade
import com.media.bus.reservation.contract.entity.ContractDetailTable
import com.media.bus.reservation.contract.entity.ContractTable
import com.media.bus.reservation.contract.entity.enums.ContractStatus
import com.media.bus.reservation.contract.service.ContractService
import com.media.bus.reservation.contract.service.InternalContractFacade
import com.media.bus.reservation.contracttarget.entity.ContractTargetTable
import com.media.bus.reservation.contracttarget.entity.enums.ContractTargetStatus
import com.media.bus.reservation.reservation.dto.request.CreateStopReservationRequest
import com.media.bus.reservation.reservation.dto.response.CreateReservationResponse
import com.media.bus.reservation.reservation.dto.response.StopInfo
import com.media.bus.reservation.reservation.entity.ReservationConsultationTable
import com.media.bus.reservation.reservation.entity.ReservationTable
import com.media.bus.reservation.reservation.entity.enums.BookingChannel
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.reservation.hold.HoldProperties
import com.media.bus.reservation.reservation.port.StopLookupPort
import com.media.bus.reservation.reservation.service.ReservationFacade
import io.mockk.every
import io.mockk.mockk
import liquibase.Liquibase
import liquibase.database.DatabaseFactory
import liquibase.database.jvm.JdbcConnection
import liquibase.resource.ClassLoaderResourceAccessor
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.jdbc.update
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.sql.DataSource

val KST: ZoneId = ZoneId.of("Asia/Seoul")

/** 오늘(한국 날짜) */
fun today(): LocalDate = LocalDate.now(KST)

/** 그날 0시(한국 시각) */
fun LocalDate.kst(): OffsetDateTime = atStartOfDay(KST).toOffsetDateTime()

/** 저장된 예약·부킹 한 줄 */
data class SavedBooking(
    val id: UUID,
    val memberId: UUID,
    val stopId: UUID,
    val status: ReservationStatus,
    val holdExpiresAt: OffsetDateTime?,
    val desiredStartDate: LocalDate,
    val channel: BookingChannel,
    val agencyId: UUID?,
    val bookingGroupId: UUID?,
    val advertiserName: String?,
    val memo: String?,
    val stopName: String?,
    val arsNo: String?,
    val contractMonths: Int?,
    val contactName: String?,
    val contactPhone: String?,
    val contactEmail: String?,
)

/** 저장된 부킹 이력 한 줄 */
data class SavedHistory(
    val action: BookingAction,
    val fromStatus: ReservationStatus?,
    val toStatus: ReservationStatus,
    val actorType: BookingActorType,
    val actorId: UUID?,
    val reason: String?,
    val holdExpiresAt: OffsetDateTime?,
)

/** 부킹 테스트 환경. 정류장 포트와 Redis만 메모리로 대신하고 서비스, 저장소, 트랜잭션은 실제 것을 쓴다 */
class BookingTestEnv(
    dataSource: DataSource,
    holdProperties: HoldProperties = HoldProperties(),
) : AutoCloseable {

    val redis = InMemoryHoldGate()

    private val stops = ConcurrentHashMap<UUID, StopInfo>()
    private val stopLookupPort = mockk<StopLookupPort>().also { port ->
        every { port.getStopByPk(any()) } answers { firstArg<Set<UUID>>().mapNotNull(stops::get) }
        every { port.getStopsByPks(any()) } answers { firstArg<Collection<UUID>>().mapNotNull(stops::get) }
    }
    private val context = reservationTestContext(dataSource, stopLookupPort, redis.gate, holdProperties)
    private val transactionTemplate = TransactionTemplate(context.getBean(PlatformTransactionManager::class.java))

    val bookings: PartnerBookingFacade get() = context.getBean(PartnerBookingFacade::class.java)
    val reservations: ReservationFacade get() = context.getBean(ReservationFacade::class.java)
    val contracts: InternalContractFacade get() = context.getBean(InternalContractFacade::class.java)
    val contractService: ContractService get() = context.getBean(ContractService::class.java)
    val locks: BookingLockRepository get() = context.getBean(BookingLockRepository::class.java)
    val lockPreparer: BookingLockPreparer get() = context.getBean(BookingLockPreparer::class.java)

    override fun close() = context.close()

    /** 서비스와 같은 트랜잭션 매니저로 [block]을 트랜잭션 하나에서 실행한다 */
    fun <T : Any> tx(block: () -> T): T = checkNotNull(transactionTemplate.execute { block() })

    /** 새 정류장을 만든다 */
    fun stop(name: String? = null, bookable: Boolean = true): StopInfo {
        val number = SEQUENCE.incrementAndGet()

        return StopInfo(
            id = UUID.randomUUID(),
            stopId = "${900_000_000 + number}",
            stopName = name ?: "테스트 정류장 $number",
            arsNo = "${90_000 + number}",
            bookable = bookable,
        ).also(::putStop)
    }

    fun putStop(stop: StopInfo) {
        stops[stop.id] = stop
    }

    fun removeStop(stopId: UUID) {
        stops.remove(stopId)
    }

    /** 메모리에 둔 정류장. 지웠거나 없으면 null */
    fun stopInfo(stopId: UUID): StopInfo? = stops[stopId]

    /** 파트너 회사로 신청한다. 병원명, 개월 수, 담당자를 주지 않으면 더미 값을 쓴다 */
    fun apply(
        agencyId: UUID,
        vararg targets: StopInfo,
        requesterId: UUID = UUID.randomUUID(),
        startDate: LocalDate = today().plusDays(30),
        advertiserName: String = TEST_ADVERTISER,
        memo: String? = null,
        contractMonths: Int = 1,
        contactName: String = TEST_CONTACT_NAME,
        contactPhone: String = TEST_CONTACT_PHONE,
        contactEmail: String = TEST_CONTACT_EMAIL,
    ): PartnerBookingBatch = bookings.create(
        CreatePartnerBookingCommand(
            agencyId = agencyId,
            requesterId = requesterId,
            stopIds = targets.map { it.id },
            desiredStartDate = startDate,
            contractMonths = contractMonths,
            advertiserName = advertiserName,
            contactName = contactName,
            contactPhone = contactPhone,
            contactEmail = contactEmail,
            memo = memo,
        ),
    )

    /** 정류장 한 곳을 신청하고 그 결과를 돌려준다 */
    fun applyOne(
        agencyId: UUID,
        stop: StopInfo,
        startDate: LocalDate = today().plusDays(30),
        contractMonths: Int = 1,
    ): PartnerBookingItem = apply(agencyId, stop, startDate = startDate, contractMonths = contractMonths).items.single()

    /** 성공해야 하는 신청. 부킹 ID를 돌려준다 */
    fun book(
        agencyId: UUID,
        stop: StopInfo,
        requesterId: UUID = UUID.randomUUID(),
        startDate: LocalDate = today().plusDays(30),
    ): UUID {
        val item = apply(agencyId, stop, requesterId = requesterId, startDate = startDate).items.single()

        return checkNotNull(item.bookingId) { "부킹을 준비하지 못했다: ${item.errorCode}" }
    }

    /** 신청하고 승인(가부킹 완료)까지 한다 */
    fun bookApproved(
        agencyId: UUID,
        stop: StopInfo,
        startDate: LocalDate = today().plusDays(30),
    ): UUID = book(agencyId, stop, startDate = startDate).also { approveAll(it) }

    /** 계약 대상을 바로 넣는다 */
    fun contractTarget(
        name: String = "테스트 대상 ${SEQUENCE.incrementAndGet()}",
        status: ContractTargetStatus = ContractTargetStatus.ACTIVE,
    ): UUID = tx {
        val adminId = UUID.randomUUID()
        ContractTargetTable.insertAndGetId {
            it[id] = UUID.randomUUID()
            it[this.name] = name
            it[this.status] = status
            it[createdBy] = adminId
            it[updatedBy] = adminId
        }.value
    }

    /** 성공해야 하는 승인. 승인은 건별이라 부킹마다 따로 승인하고 결과를 요청 순서로 돌려준다 */
    fun approveAll(
        vararg bookingIds: UUID,
        reason: String? = null,
        adminId: UUID = UUID.randomUUID(),
    ): List<ValueChange> = bookingIds.map { bookings.approve(adminId, it, reason) }

    /** 일반 회원으로 예약하고 그 결과를 돌려준다 */
    fun reserve(
        memberId: UUID,
        stop: StopInfo,
        startDate: LocalDate = today().plusDays(30),
    ): CreateReservationResponse.Item = reservations.createReservation(
        MemberPrincipal(memberId, MemberType.MEMBER, true, emptySet(), LoginSite.USER),
        CreateStopReservationRequest(setOf(stop.id), OffsetDateTime.now(KST), startDate),
    ).results.single()

    /** 성공해야 하는 회원 예약. 예약 ID를 돌려준다 */
    fun reserved(memberId: UUID, stop: StopInfo): UUID {
        val item = reserve(memberId, stop)

        return checkNotNull(item.reservationId) { "회원 예약을 준비하지 못했다: ${item.errorCode}" }
    }

    /** 정류장 이름과 번호를 저장하지 않던 때의 회원 예약을 넣는다. 잠금 행도 만들지 않는다 */
    fun insertOldReservation(stop: StopInfo, status: ReservationStatus = ReservationStatus.PENDING): UUID = tx {
        ReservationTable.insertAndGetId {
            it[memberId] = UUID.randomUUID()
            it[stopId] = stop.id
            it[this.status] = status
            it[holdExpiresAt] = OffsetDateTime.now(KST).plusDays(7)
            it[consultationRequestedAt] = OffsetDateTime.now(KST)
            it[desiredContractStartDate] = today().plusDays(30)
        }.value
    }

    /** 계약을 바로 넣는다. 기간은 시작을 포함하고 끝을 포함하지 않는다 */
    fun insertContract(
        stop: StopInfo,
        start: OffsetDateTime,
        end: OffsetDateTime,
        status: ContractStatus = ContractStatus.ACTIVE,
    ) {
        tx {
            ContractTable.insert {
                it[id] = UUID.randomUUID()
                it[stopId] = stop.id
                it[contractName] = "테스트 계약"
                it[this.status] = status
                it[contractStartDate] = start
                it[contractEndDate] = end
            }
        }
    }

    fun setHoldExpiresAt(id: UUID, at: OffsetDateTime): Int =
        tx { ReservationTable.update({ ReservationTable.id eq id }) { it[holdExpiresAt] = at } }

    /** 만료 시각이 지났지만 아직 정리되지 않은 상태로 만든다 */
    fun passHold(id: UUID): Int = setHoldExpiresAt(id, OffsetDateTime.now(KST).minusMinutes(1))

    fun setCreatedAt(id: UUID, at: OffsetDateTime): Int =
        tx { ReservationTable.update({ ReservationTable.id eq id }) { it[createdAt] = at } }

    fun setDesiredStartDate(id: UUID, date: LocalDate): Int =
        tx { ReservationTable.update({ ReservationTable.id eq id }) { it[desiredContractStartDate] = date } }

    fun saved(id: UUID): SavedBooking = tx { ReservationTable.selectAll().where { ReservationTable.id eq id }.single().toSaved() }

    /** 정류장에 저장된 모든 줄 */
    fun savedOn(stop: StopInfo): List<SavedBooking> =
        tx { ReservationTable.selectAll().where { ReservationTable.stopId eq stop.id }.map { it.toSaved() } }

    fun savedBy(agencyId: UUID): List<SavedBooking> =
        tx { ReservationTable.selectAll().where { ReservationTable.agencyId eq agencyId }.map { it.toSaved() } }

    /** 부킹 이력을 쌓인 순서로 돌려준다 */
    fun historyOf(id: UUID): List<SavedHistory> = tx {
        ReservationHistoryTable.selectAll()
            .where { ReservationHistoryTable.reservationId eq id }
            .orderBy(ReservationHistoryTable.createdAt to SortOrder.ASC, ReservationHistoryTable.id to SortOrder.ASC)
            .map {
                SavedHistory(
                    action = it[ReservationHistoryTable.action],
                    fromStatus = it[ReservationHistoryTable.fromStatus],
                    toStatus = it[ReservationHistoryTable.toStatus],
                    actorType = it[ReservationHistoryTable.actorType],
                    actorId = it[ReservationHistoryTable.actorId],
                    reason = it[ReservationHistoryTable.reason],
                    holdExpiresAt = it[ReservationHistoryTable.holdExpiresAt],
                )
            }
    }

    /** 회원 예약의 상담 이력을 쌓인 순서로 돌려준다 */
    fun consultationsOf(id: UUID): List<ReservationStatus> = tx {
        ReservationConsultationTable.selectAll()
            .where { ReservationConsultationTable.reservationId eq id }
            .orderBy(ReservationConsultationTable.createdAt)
            .map { it[ReservationConsultationTable.status] }
    }

    fun lockRowCount(key: String): Long = tx { BookingLockTable.selectAll().where { BookingLockTable.lockKey eq key }.count() }

    fun contractCountOn(stop: StopInfo): Long = tx { ContractTable.selectAll().where { ContractTable.stopId eq stop.id }.count() }

    private fun ResultRow.toSaved() = SavedBooking(
        id = this[ReservationTable.id].value,
        memberId = this[ReservationTable.memberId],
        stopId = this[ReservationTable.stopId],
        status = this[ReservationTable.status],
        holdExpiresAt = this[ReservationTable.holdExpiresAt],
        desiredStartDate = this[ReservationTable.desiredContractStartDate],
        channel = this[ReservationTable.channel],
        agencyId = this[ReservationTable.agencyId],
        bookingGroupId = this[ReservationTable.bookingGroupId],
        advertiserName = this[ReservationTable.advertiserName],
        memo = this[ReservationTable.requestMemo],
        stopName = this[ReservationTable.stopName],
        arsNo = this[ReservationTable.arsNo],
        contractMonths = this[ReservationTable.contractMonths],
        contactName = this[ReservationTable.contactName],
        contactPhone = this[ReservationTable.contactPhone],
        contactEmail = this[ReservationTable.contactEmail],
    )

    companion object {

        private val SEQUENCE = AtomicInteger()

        const val TEST_ADVERTISER = "테스트병원"

        const val TEST_CONTACT_NAME = "테스트담당"

        const val TEST_CONTACT_PHONE = "010-0000-0000"

        const val TEST_CONTACT_EMAIL = "contact@example.com"

        /** 빈 H2에 예약 모듈의 테이블을 만들어 띄운다 */
        fun h2(holdProperties: HoldProperties = HoldProperties()): BookingTestEnv {
            val name = "booking_${UUID.randomUUID().toString().take(8)}"
            val env = BookingTestEnv(DriverManagerDataSource("jdbc:h2:mem:$name;MODE=PostgreSQL;DB_CLOSE_DELAY=-1"), holdProperties)
            env.tx {
                TransactionManager.current().exec("CREATE SCHEMA IF NOT EXISTS reservation")
                SchemaUtils.create(
                    ReservationTable,
                    ReservationConsultationTable,
                    ReservationHistoryTable,
                    BookingLockTable,
                    ContractTable,
                    ContractDetailTable,
                    ContractTargetTable,
                    BookingConfirmGroupTable,
                    BookingConfirmItemTable,
                    PartnerBookingSettingTable,
                )
            }

            return env
        }

        /** 일회용 PostgreSQL에 changelog를 적용한다 */
        fun migratePostgres(dataSource: DataSource) {
            dataSource.connection.use { connection ->
                val database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(JdbcConnection(connection))
                Liquibase("db/changelog/reservation/db.changelog-master.xml", ClassLoaderResourceAccessor(), database).update("")
            }
        }
    }
}
