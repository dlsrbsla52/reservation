package com.media.bus.app.support

import com.media.bus.app.web.seedTestRegions
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.iam.audit.entity.AuditLogTable
import com.media.bus.iam.audit.entity.enumerated.AuditActorType
import com.media.bus.iam.audit.entity.enumerated.AuditResult
import com.media.bus.iam.member.entity.MemberEntity
import com.media.bus.iam.port.StopGradeAdminPort
import com.media.bus.iam.sales.entity.SalesAgencyEntity
import com.media.bus.iam.sales.zone.entity.SalesZoneDistrictTable
import com.media.bus.iam.sales.zone.entity.SalesZoneTable
import com.media.bus.reservation.booking.dto.ConfirmBookingsCommand
import com.media.bus.reservation.booking.dto.ConfirmItemCommand
import com.media.bus.reservation.booking.dto.ConfirmNotes
import com.media.bus.reservation.booking.dto.ConfirmResult
import com.media.bus.reservation.booking.dto.ConfirmTerms
import com.media.bus.reservation.booking.dto.CreatePartnerBookingCommand
import com.media.bus.reservation.booking.entity.BookingConfirmGroupTable
import com.media.bus.reservation.booking.entity.BookingConfirmItemTable
import com.media.bus.reservation.booking.entity.PartnerBookingSettingEntity
import com.media.bus.reservation.booking.entity.PartnerBookingSettingTable
import com.media.bus.reservation.booking.entity.ReservationHistoryTable
import com.media.bus.reservation.booking.entity.enums.BookingAction
import com.media.bus.reservation.booking.entity.enums.UnitPriceSource
import com.media.bus.reservation.booking.service.PartnerBookingFacade
import com.media.bus.reservation.contract.entity.ContractTable
import com.media.bus.reservation.contract.entity.enums.ContractStatus
import com.media.bus.reservation.contract.pricing.PaymentPlan
import com.media.bus.reservation.contracttarget.entity.ContractTargetEntity
import com.media.bus.reservation.contracttarget.entity.ContractTargetTable
import com.media.bus.reservation.contracttarget.entity.enums.ContractTargetStatus
import com.media.bus.reservation.reservation.entity.ReservationEntity
import com.media.bus.reservation.reservation.entity.ReservationTable
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.reservation.service.ReservationFacade
import com.media.bus.reservation.slot.StopSlot
import com.media.bus.stop.entity.StopPriceEntity
import com.media.bus.stop.entity.StopPriceTable
import com.media.bus.stop.entity.StopTable
import com.media.bus.stop.grade.entity.GradeTableTable
import com.media.bus.stop.grade.entity.ManagedStopTable
import com.media.bus.stop.grade.entity.StopGradeTable
import com.media.bus.stop.grade.entity.enums.GradeTableStatus
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteAll
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.springframework.context.ApplicationContext
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.math.BigDecimal
import java.net.URLEncoder
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

val KST: ZoneId = ZoneId.of("Asia/Seoul")

/** 부킹 관리 테스트가 만든 관리 대상 정류장. grade는 만들 때 넣은 등급이다 */
data class AdminBookingStop(
    val id: UUID,
    val stop: TestStop,
    val grade: String? = null,
)

/** 테스트가 만든 회사 */
data class TestAgency(
    val id: UUID,
    val name: String,
)

/** 테스트가 만든 판매 구역과 지역 코드별 배정 ID */
data class TestZone(
    val id: String,
    val districts: Map<String, String>,
)

/** 테스트가 만든 계약 대상 */
data class TestTarget(
    val id: UUID,
    val name: String,
    val businessNo: String,
    val address: String,
    val memo: String,
)

/** 신청할 때 넣는 담당자 */
data class TestContact(
    val name: String,
    val phone: String,
    val email: String,
)

/** 확정 줄의 글자 칸 넷(시안, 관리보고일자, 교체, 비고) */
data class TestNotes(
    val creativeNote: String? = null,
    val reportNote: String? = null,
    val replacementNote: String? = null,
    val note: String? = null,
)

/** 부킹 한 건의 상태, 만료 일시, 확정 그룹, 이력 수 */
data class BookingSnapshot(
    val status: ReservationStatus,
    val holdExpiresAt: OffsetDateTime?,
    val confirmGroupId: UUID?,
    val historyCount: Long,
)

/** 처리 결과의 한 건 */
data class ProcessOutcome(
    val bookingId: String,
    val success: Boolean,
    val errorCode: String?,
    val hasMessage: Boolean,
)

/** 확정·미리 확인·확정 정보 수정 응답 */
data class ConfirmReply(
    val confirmed: Boolean,
    val confirmGroupId: String?,
    val items: List<ConfirmItemView>,
    val failures: List<ConfirmFailureView>,
)

/** 서버가 정한 확정 값 한 건. 단가는 원 단위 정수다 */
data class ConfirmItemView(
    val bookingId: String,
    val arsNo: String?,
    val stopName: String?,
    val grade: String?,
    val unitPrice: Long?,
    val unitPriceSource: String?,
    val regionName: String?,
)

/** 확정하지 못한 부킹 한 건 */
data class ConfirmFailureView(
    val bookingId: String,
    val stopName: String?,
    val errorCode: String,
    val hasMessage: Boolean,
    val conflicts: List<ConfirmConflictView>,
)

/** 확정 기간과 겹친 계약 한 건 */
data class ConfirmConflictView(
    val contractId: String,
    val contractorName: String,
    val startDate: String,
    val endDate: String,
)

/** 확정 그룹 행의 값 */
data class GroupRow(
    val agencyId: UUID,
    val contractTargetId: UUID,
    val bookingDate: LocalDate,
    val contractStartDate: LocalDate,
    val contractEndDate: LocalDate,
    val paymentType: PaymentPlan,
    val confirmedBy: UUID,
    val previousGroupId: UUID?,
)

/** 확정 줄의 값. 단가는 원 단위 정수다 */
data class ItemRow(
    val standardStopId: String,
    val arsNo: String?,
    val stopName: String,
    val grade: String,
    val unitPrice: Long,
    val unitPriceSource: UnitPriceSource,
    val regionName: String?,
    val notes: TestNotes,
)

/** 감사 로그 한 줄 */
data class BookingAudit(
    val action: String,
    val targetType: String?,
    val targetId: String?,
    val actorType: AuditActorType,
    val result: AuditResult,
    val detail: String,
)

/** 부킹 관리 API 테스트의 준비 데이터와 요청. 부킹은 reservation의 PartnerBookingFacade로 신청하고 정류장·등급·단가·구역·계약 대상은 DB와 관리자 API로 만든다 */
class PartnerBookingAdminFixture(
    val api: PartnerApiFixture,
    private val context: ApplicationContext,
) {

    val token: String = UUID.randomUUID().toString().take(8)

    val bookings: PartnerBookingFacade get() = context.getBean(PartnerBookingFacade::class.java)

    val reservations: ReservationFacade get() = context.getBean(ReservationFacade::class.java)

    val defaultTarget: TestTarget by lazy { target() }

    private val jsonMapper: JsonMapper get() = context.getBean(JsonMapper::class.java)
    private val zoneAdmin by lazy { api.admin() }
    private val nextLine = AtomicInteger()
    private val nextStop = AtomicInteger()
    private val stopsByBooking = ConcurrentHashMap<UUID, AdminBookingStop>()

    /** 테이블을 만들고 등급표와 등급별 단가와 판매 구역과 부킹 설정을 비운다. 적용 중인 등급표, 지역 배정, 설정은 DB에 하나씩만 있어야 해서 테스트마다 비운다 */
    fun prepare() {
        api.prepareTables()
        api.inTransaction {
            seedTestRegions()
            clearGradeTables()
            deleteGradePrices()
            SalesZoneDistrictTable.deleteAll()
            SalesZoneTable.deleteAll()
            PartnerBookingSettingTable.deleteAll()
        }
    }

    fun today(): LocalDate = LocalDate.now(KST)

    /** 그날 0시(한국 시각) */
    fun startOf(date: LocalDate): OffsetDateTime = date.atStartOfDay(KST).toOffsetDateTime()

    /** 따로 정하지 않은 확정의 시작일. 신청의 기본 희망 시작일과 같다 */
    fun periodStart(): LocalDate = today().plusDays(30)

    /** 따로 정하지 않은 확정의 종료일 */
    fun periodEnd(): LocalDate = periodStart().plusDays(59)

    fun agency(): TestAgency = api.inTransaction {
        val agency = SalesAgencyEntity.create("테스트파트너-${UUID.randomUUID().toString().take(8)}", UUID.randomUUID())
        TestAgency(agency.id.value, agency.name)
    }

    /** 계정 만들기 API로 회사에 연결된 파트너 계정을 만든다. 이름은 10자 이하다 */
    fun partner(agencyId: UUID, name: String = "테스트직원"): SavedMember {
        val loginId = api.newLoginId()
        val response = api.send("POST", api.accountsPath(agencyId), zoneAdmin.headers, api.accountBody(loginId, memberName = name))
        api.assertSuccess(response)

        val memberId = UUID.fromString(api.data(response).path("memberId").asString())

        return SavedMember(memberId, loginId, api.emailOf(loginId), PartnerApiFixture.PASSWORD)
    }

    /** 이름을 정한 관리자를 만들고 모든 권한이 있는 관리자 사이트 세션을 돌려준다 */
    fun admin(name: String, type: MemberType = MemberType.ADMIN_MASTER): LoggedIn {
        val admin = api.admin(type)
        api.inTransaction { MemberEntity[admin.member.id].memberName = name }

        return admin
    }

    /** 이름을 정한 일반 회원을 만든다(계약자) */
    fun namedMember(name: String): UUID {
        val member = api.saveMember(MemberType.MEMBER)
        api.inTransaction { MemberEntity[member.id].memberName = name }

        return member.id
    }

    /** 관리 대상 정류장을 만든다. grade가 없으면 등급표에 넣지 않고, region이 없으면 지역을 모르는 정류장이며, price가 없으면 정류장 예외 단가가 없다 */
    fun stop(
        region: String? = HOME_REGION,
        grade: String? = "SA",
        price: Long? = STOP_PRICE,
    ): AdminBookingStop = api.inTransaction {
        val stop = newTestStop("테스트 정류장 $token-${nextStop.incrementAndGet()}")
        val id = stop.save(longitude = "126.9123456", latitude = "37.5123456")
        saveManagedStop(id, region = region)
        if (grade != null) addGradeLine(stop, id, grade)
        if (price != null) StopPriceEntity.create(id, BigDecimal.valueOf(price), UUID.randomUUID())
        AdminBookingStop(id, stop, grade)
    }

    /** 적용 중인 등급표에서 정류장의 줄을 지워 등급이 없는 정류장으로 만든다 */
    fun removeGrade(vararg stops: AdminBookingStop) = api.inTransaction {
        stops.forEach { target -> StopGradeTable.deleteWhere { StopGradeTable.standardStopId eq target.stop.stopId } }
    }

    /** 적용 중인 등급표에서 정류장의 등급을 바꾼다 */
    fun changeGrade(stop: AdminBookingStop, grade: String) = api.inTransaction {
        StopGradeTable.update({ StopGradeTable.standardStopId eq stop.stop.stopId }) { it[StopGradeTable.grade] = grade }
    }

    /** 등급별 단가 한 줄을 적용 시작일과 함께 더한다. 같은 등급과 시작일은 한 줄만 넣을 수 있다 */
    fun putGradePrice(
        grade: String,
        effectiveFrom: LocalDate,
        monthlyPrice: Long,
    ) = api.inTransaction { saveGradePrice(grade, effectiveFrom, monthlyPrice) }

    /** 등급별 단가를 모두 지운다 */
    fun clearGradePrices() = api.inTransaction { deleteGradePrices() }

    /** 정류장 예외 단가를 바꾼다. null이면 지운다 */
    fun setStopPrice(stop: AdminBookingStop, price: Long?) = api.inTransaction {
        StopPriceTable.deleteWhere { StopPriceTable.stopId eq stop.id }
        if (price != null) StopPriceEntity.create(stop.id, BigDecimal.valueOf(price), UUID.randomUUID())
    }

    /** 정류장 이름을 바꾼다 */
    fun renameStop(stop: AdminBookingStop, name: String) = api.inTransaction {
        StopTable.update({ StopTable.id eq stop.id }) { it[stopName] = name }
    }

    /** 관리 대상 정류장의 지역 코드를 바꾼다. null이면 지역을 모르는 정류장이다 */
    fun changeRegion(stop: AdminBookingStop, region: String?) = api.inTransaction {
        ManagedStopTable.update({ ManagedStopTable.stopId eq stop.id }) { it[regionCode] = region }
    }

    /** 관리 대상 정류장 목록이 보여 주는 그 정류장의 지역 이름 */
    fun regionNameOf(stop: AdminBookingStop): String? {
        val page = context.getBean(StopGradeAdminPort::class.java).getManagedStops(stop.stop.name, null, 0, MANAGED_PAGE_SIZE)

        return page.items.single { it.stopId == stop.id }.regionName
    }

    /** 판매 구역 관리 API로 구역을 만들고 오늘부터 지역을 넣는다 */
    fun zone(
        zoneType: String,
        agencyId: UUID?,
        vararg regionCodes: String,
    ): TestZone {
        val body = buildMap {
            put("name", "구역-${UUID.randomUUID().toString().take(8)}")
            put("zoneType", zoneType)
            agencyId?.let { put("agencyId", it.toString()) }
        }
        val created = api.send("POST", ZONE_PATH, zoneAdmin.headers, jsonMapper.writeValueAsString(body))
        api.assertSuccess(created)
        val zoneId = api.data(created).path("id").asString()
        val districtsBody = jsonMapper.writeValueAsString(mapOf("regionCodes" to regionCodes.toList(), "effectiveFrom" to today().toString()))
        val added = api.send("POST", "$ZONE_PATH/$zoneId/districts", zoneAdmin.headers, districtsBody)
        api.assertSuccess(added)

        return TestZone(zoneId, api.data(added).path("districts").associate { it.path("regionCode").asString() to it.path("id").asString() })
    }

    /** 오늘 넣은 지역 배정을 지운다(마지막 적용일이 시작일보다 앞) */
    fun removeDistrict(zone: TestZone, regionCode: String) {
        val path = "$ZONE_PATH/${zone.id}/districts/${zone.districts.getValue(regionCode)}?effectiveTo=${today().minusDays(1)}"
        api.assertSuccess(api.send("DELETE", path, zoneAdmin.headers))
    }

    /** 계약 대상을 DB에 바로 만든다. 값은 모두 지어낸 ASCII 표시라 응답과 감사 로그에서 찾을 수 있다 */
    fun target(status: ContractTargetStatus = ContractTargetStatus.ACTIVE): TestTarget {
        val marker = UUID.randomUUID().toString()
        val businessNo = marker.filter(Char::isDigit).padEnd(BUSINESS_NO_LENGTH, '7').take(BUSINESS_NO_LENGTH)
        val id = api.inTransaction {
            ContractTargetEntity.create("target-$marker", businessNo, "address-$marker", "target-memo-$marker", UUID.randomUUID()).id.value
        }
        if (status != ContractTargetStatus.ACTIVE) changeTarget(id, status)

        return TestTarget(id, "target-$marker", businessNo, "address-$marker", "target-memo-$marker")
    }

    fun changeTarget(targetId: UUID, status: ContractTargetStatus) =
        api.inTransaction { ContractTargetTable.update({ ContractTargetTable.id eq targetId }) { it[ContractTargetTable.status] = status } }

    /** 부킹 설정 행을 바로 쓴다. null이면 만료 없음이다 */
    fun holdDays(days: Int?) = api.inTransaction {
        PartnerBookingSettingTable.deleteAll()
        PartnerBookingSettingEntity.create(days, UUID.randomUUID(), OffsetDateTime.now(KST))
    }

    /** DB의 기본 유지 기간. 행이 없거나 값이 없으면 null이다 */
    fun holdDaysInDb(): Int? = api.inTransaction {
        PartnerBookingSettingTable.selectAll().firstOrNull()?.get(PartnerBookingSettingTable.defaultHoldDays) ?: NO_DAYS
    }.takeIf { it != NO_DAYS }

    /** 설정 행 수. 한 번도 저장하지 않았으면 0이다 */
    fun settingRowCount(): Long = api.inTransaction { PartnerBookingSettingTable.selectAll().count() }

    /** 다른 테스트와 겹치지 않는 지어낸 담당자 */
    fun contact(): TestContact {
        val marker = UUID.randomUUID().toString().take(8)
        val digits = UUID.randomUUID().toString().filter(Char::isDigit).padEnd(PHONE_DIGITS, '3').take(PHONE_DIGITS)

        return TestContact("담당-$marker", "010-9$digits", "contact-$marker@example.com")
    }

    /** 신청 명령. 개월 수, 병원명, 담당자는 신청의 필수 칸이다 */
    fun command(
        agencyId: UUID,
        requesterId: UUID,
        stops: List<AdminBookingStop>,
        startDate: LocalDate = today().plusDays(30),
        advertiserName: String = ADVERTISER,
        memo: String? = null,
        contact: TestContact = CONTACT,
    ): CreatePartnerBookingCommand = CreatePartnerBookingCommand(
        agencyId,
        requesterId,
        stops.map { it.id },
        startDate,
        CONTRACT_MONTHS,
        advertiserName,
        contact.name,
        contact.phone,
        contact.email,
        memo,
    )

    /** 한 번에 신청하고 정류장 순서대로 부킹 ID를 돌려준다. 모두 성공해야 한다 */
    fun book(
        agencyId: UUID,
        requesterId: UUID,
        vararg stops: AdminBookingStop,
        startDate: LocalDate = today().plusDays(30),
        advertiserName: String = ADVERTISER,
        memo: String? = null,
        contact: TestContact = CONTACT,
    ): List<UUID> {
        val items = bookings.create(command(agencyId, requesterId, stops.toList(), startDate, advertiserName, memo, contact)).items
        assertThat(items.map { it.errorCode }).describedAs("부킹 준비").containsOnlyNulls()
        val ids = items.map { checkNotNull(it.bookingId) }
        ids.zip(stops).forEach { (id, stop) -> stopsByBooking[id] = stop }

        return ids
    }

    /** reservation 모듈로 바로 한 건씩 승인한다. 준비용이라 거래 중지·등급을 보지 않고 감사 로그도 남지 않는다 */
    fun approveDirectly(vararg bookingIds: UUID) = bookingIds.forEach { bookings.approve(UUID.randomUUID(), it, null) }

    /** reservation 모듈로 바로 한 그룹으로 확정하고 그룹 ID를 돌려준다. 준비용이라 단가는 직접 입력한 값이고 지역은 없으며 감사 로그도 남지 않는다 */
    fun confirmDirectly(
        vararg bookingIds: UUID,
        start: LocalDate = periodStart(),
        end: LocalDate = periodEnd(),
        targetId: UUID = defaultTarget.id,
        notes: TestNotes = TestNotes(),
    ): UUID {
        val items = bookingIds.map { id ->
            val stop = stopsByBooking.getValue(id)
            ConfirmItemCommand(
                bookingId = id,
                standardStopId = stop.stop.stopId,
                arsNo = stop.stop.arsNo,
                stopName = stop.stop.name,
                grade = stop.grade ?: "SA",
                unitPrice = BigDecimal.valueOf(DIRECT_PRICE),
                unitPriceSource = UnitPriceSource.MANUAL,
                regionName = null,
                notes = ConfirmNotes(notes.creativeNote, notes.reportNote, notes.replacementNote, notes.note),
            )
        }
        val terms = ConfirmTerms(targetId, today(), start, end, PaymentPlan.MONTHLY)
        val command = ConfirmBookingsCommand(bookingIds.toList(), terms, items)
        val result = bookings.confirm(UUID.randomUUID(), command)
        assertThat(result).describedAs("확정 준비").isInstanceOf(ConfirmResult.Confirmed::class.java)

        return checkNotNull((result as ConfirmResult.Confirmed).groupId)
    }

    /** 만료 시각을 지나게 하고 만료 정리를 돌린다 */
    fun expire(bookingId: UUID) {
        setHoldExpiresAt(bookingId, OffsetDateTime.now(KST).minusMinutes(1))
        reservations.expireOverdueHolds()
    }

    /** 회원 예약을 바로 만든다 */
    fun memberReservation(): UUID {
        val stop = stop()

        return api.inTransaction {
            ReservationEntity.create(
                memberId = UUID.randomUUID(),
                stopId = stop.id,
                slotNo = StopSlot.DEFAULT_NO,
                consultationRequestedAt = OffsetDateTime.now(KST),
                desiredContractStartDate = today().plusDays(30),
                holdExpiresAt = OffsetDateTime.now(KST).plusDays(7),
            ).id.value
        }
    }

    /** 계약을 바로 넣고 ID를 돌려준다. 기간은 시작을 포함하고 끝을 포함하지 않는다 */
    fun contract(
        stop: AdminBookingStop,
        start: OffsetDateTime,
        end: OffsetDateTime,
        status: ContractStatus = ContractStatus.ACTIVE,
        memberId: UUID? = null,
        name: String = "테스트 계약",
    ): UUID = api.inTransaction {
        val contractId = UUID.randomUUID()
        ContractTable.insert {
            it[id] = contractId
            it[stopId] = stop.id
            it[ContractTable.memberId] = memberId
            it[contractName] = name
            it[ContractTable.status] = status
            it[contractStartDate] = start
            it[contractEndDate] = end
        }
        contractId
    }

    fun setCreatedAt(bookingId: UUID, at: OffsetDateTime) =
        api.inTransaction { ReservationTable.update({ ReservationTable.id eq bookingId }) { it[createdAt] = at } }

    fun setDesiredStartDate(bookingId: UUID, date: LocalDate) =
        api.inTransaction { ReservationTable.update({ ReservationTable.id eq bookingId }) { it[desiredContractStartDate] = date } }

    fun setHoldExpiresAt(bookingId: UUID, at: OffsetDateTime) =
        api.inTransaction { ReservationTable.update({ ReservationTable.id eq bookingId }) { it[holdExpiresAt] = at } }

    /** 확정 그룹의 기간을 바로 바꾼다(종료일이 지난 그룹 준비용) */
    fun setGroupPeriod(
        groupId: UUID,
        start: LocalDate,
        end: LocalDate,
    ) = api.inTransaction {
        BookingConfirmGroupTable.update({ BookingConfirmGroupTable.id eq groupId }) {
            it[contractStartDate] = start
            it[contractEndDate] = end
        }
    }

    fun groupOf(bookingId: UUID): UUID = api.inTransaction {
        checkNotNull(ReservationTable.selectAll().where { ReservationTable.id eq bookingId }.single()[ReservationTable.bookingGroupId])
    }

    fun snapshot(bookingId: UUID): BookingSnapshot = api.inTransaction {
        val row = ReservationTable.selectAll().where { ReservationTable.id eq bookingId }.single()
        val historyCount = ReservationHistoryTable.selectAll().where { ReservationHistoryTable.reservationId eq bookingId }.count()
        BookingSnapshot(row[ReservationTable.status], row[ReservationTable.holdExpiresAt], row[ReservationTable.confirmGroupId], historyCount)
    }

    fun statusOf(bookingId: UUID): ReservationStatus = snapshot(bookingId).status

    /** 이력 동작을 오래된 것부터 돌려준다 */
    fun actionsOf(bookingId: UUID): List<BookingAction> = api.inTransaction {
        ReservationHistoryTable.selectAll()
            .where { ReservationHistoryTable.reservationId eq bookingId }
            .orderBy(ReservationHistoryTable.createdAt to SortOrder.ASC, ReservationHistoryTable.id to SortOrder.ASC)
            .map { it[ReservationHistoryTable.action] }
    }

    fun groupRow(groupId: UUID): GroupRow = api.inTransaction {
        val row = BookingConfirmGroupTable.selectAll().where { BookingConfirmGroupTable.id eq groupId }.single()
        GroupRow(
            agencyId = row[BookingConfirmGroupTable.agencyId],
            contractTargetId = row[BookingConfirmGroupTable.contractTargetId],
            bookingDate = row[BookingConfirmGroupTable.bookingDate],
            contractStartDate = row[BookingConfirmGroupTable.contractStartDate],
            contractEndDate = row[BookingConfirmGroupTable.contractEndDate],
            paymentType = row[BookingConfirmGroupTable.paymentType],
            confirmedBy = row[BookingConfirmGroupTable.confirmedBy],
            previousGroupId = row[BookingConfirmGroupTable.previousGroupId],
        )
    }

    /** 회사의 확정 그룹 수 */
    fun groupCount(agencyId: UUID): Long =
        api.inTransaction { BookingConfirmGroupTable.selectAll().where { BookingConfirmGroupTable.agencyId eq agencyId }.count() }

    /** 그룹에 든 줄을 부킹 ID별로 돌려준다 */
    fun itemRows(groupId: UUID): Map<UUID, ItemRow> = api.inTransaction {
        BookingConfirmItemTable.selectAll().where { BookingConfirmItemTable.groupId eq groupId }.associate { row ->
            row[BookingConfirmItemTable.reservationId].value to ItemRow(
                standardStopId = row[BookingConfirmItemTable.standardStopId],
                arsNo = row[BookingConfirmItemTable.arsNo],
                stopName = row[BookingConfirmItemTable.stopName],
                grade = row[BookingConfirmItemTable.grade],
                unitPrice = row[BookingConfirmItemTable.unitPrice].longValueExact(),
                unitPriceSource = row[BookingConfirmItemTable.unitPriceSource],
                regionName = row[BookingConfirmItemTable.regionName],
                notes = TestNotes(
                    row[BookingConfirmItemTable.creativeNote],
                    row[BookingConfirmItemTable.reportNote],
                    row[BookingConfirmItemTable.replacementNote],
                    row[BookingConfirmItemTable.note],
                ),
            )
        }
    }

    /** 부킹이 든 줄의 수(그룹을 가리지 않음) */
    fun itemCountOf(bookingId: UUID): Long =
        api.inTransaction { BookingConfirmItemTable.selectAll().where { BookingConfirmItemTable.reservationId eq bookingId }.count() }

    /** 그 그룹에 든 그 부킹의 줄 */
    fun itemRow(groupId: UUID, bookingId: UUID): ItemRow = itemRows(groupId).getValue(bookingId)

    /** 관리자가 남긴 감사 로그를 남긴 순서로 돌려준다 */
    fun audits(adminId: UUID): List<BookingAudit> = api.inTransaction {
        AuditLogTable.selectAll()
            .where { AuditLogTable.actorId eq adminId.toString() }
            .orderBy(AuditLogTable.createdAt to SortOrder.ASC, AuditLogTable.id to SortOrder.ASC)
            .map {
                BookingAudit(
                    action = it[AuditLogTable.action],
                    targetType = it[AuditLogTable.targetType],
                    targetId = it[AuditLogTable.targetId],
                    actorType = it[AuditLogTable.actorType],
                    result = it[AuditLogTable.result],
                    detail = it[AuditLogTable.detail].orEmpty(),
                )
            }
    }

    /** 감사 로그 detail(JSON)의 모든 값을 글자로 모은다 */
    fun detailValues(detail: String): List<String> = scalars(api.json(detail))

    fun list(headers: Map<String, String>, query: String = ""): HttpResponse<String> = api.send("GET", "$BOOKING_PATH$query", headers)

    fun detail(headers: Map<String, String>, bookingId: Any): HttpResponse<String> = api.send("GET", "$BOOKING_PATH/$bookingId", headers)

    /** 건별 승인. 사유가 null이면 칸을 넣지 않는다 */
    fun approve(
        headers: Map<String, String>,
        bookingIds: List<Any>,
        reason: String? = null,
    ): HttpResponse<String> = process(headers, "approve", body(bookingIds, reason?.let { "reason" to it }))

    fun checkConfirm(
        headers: Map<String, String>,
        bookingIds: List<Any>,
        start: LocalDate = periodStart(),
        end: LocalDate = periodEnd(),
        targetId: UUID = defaultTarget.id,
        items: List<Map<String, Any>>? = null,
    ): HttpResponse<String> = process(headers, "confirm/check", confirmBody(bookingIds, start, end, targetId, today(), "MONTHLY", items))

    fun confirm(
        headers: Map<String, String>,
        bookingIds: List<Any>,
        start: LocalDate = periodStart(),
        end: LocalDate = periodEnd(),
        targetId: UUID = defaultTarget.id,
        items: List<Map<String, Any>>? = null,
    ): HttpResponse<String> = process(headers, "confirm", confirmBody(bookingIds, start, end, targetId, today(), "MONTHLY", items))

    fun updateConfirm(
        headers: Map<String, String>,
        bookingIds: List<Any>,
        start: LocalDate,
        end: LocalDate,
        targetId: UUID = defaultTarget.id,
        items: List<Map<String, Any>>? = null,
    ): HttpResponse<String> = process(headers, "confirm/update", confirmBody(bookingIds, start, end, targetId, today(), "MONTHLY", items))

    fun revert(
        headers: Map<String, String>,
        bookingIds: List<Any>,
        reason: String,
    ): HttpResponse<String> = process(headers, "confirm/revert", body(bookingIds, "reason" to reason))

    /** 글자 칸 수정. null인 칸은 넣지 않는다 */
    fun updateNotes(
        headers: Map<String, String>,
        bookingId: Any,
        notes: TestNotes,
    ): HttpResponse<String> = api.send("PUT", "$BOOKING_PATH/$bookingId/confirm-notes", headers, notesBody(notes))

    fun reject(
        headers: Map<String, String>,
        bookingIds: List<Any>,
        reason: String,
    ): HttpResponse<String> = process(headers, "reject", body(bookingIds, "reason" to reason))

    fun cancelApproval(
        headers: Map<String, String>,
        bookingIds: List<Any>,
        reason: String,
    ): HttpResponse<String> = process(headers, "cancel-approval", body(bookingIds, "reason" to reason))

    /** 기한 변경. holdExpiresAt이 null이면 만료 없음으로 바꾼다 */
    fun hold(
        headers: Map<String, String>,
        bookingIds: List<Any>,
        holdExpiresAt: OffsetDateTime?,
    ): HttpResponse<String> = process(headers, "hold", holdBody(bookingIds, holdExpiresAt == null, holdExpiresAt))

    fun setting(headers: Map<String, String>): HttpResponse<String> = api.send("GET", "$BOOKING_PATH/setting", headers)

    /** 설정 변경. days가 null이면 만료 없음으로 바꾼다 */
    fun putSetting(headers: Map<String, String>, days: Int?): HttpResponse<String> =
        putSettingBody(headers, settingBody(days == null, days))

    fun putSettingBody(headers: Map<String, String>, body: String): HttpResponse<String> =
        api.send("PUT", "$BOOKING_PATH/setting", headers, body)

    /** 처리 API에 본문을 그대로 보낸다 */
    fun process(
        headers: Map<String, String>,
        action: String,
        body: String,
    ): HttpResponse<String> = api.send("POST", "$BOOKING_PATH/$action", headers, body)

    fun body(bookingIds: List<Any>, vararg fields: Pair<String, Any>?): String {
        val body = buildMap<String, Any> {
            put("bookingIds", bookingIds.map { it.toString() })
            fields.filterNotNull().forEach { (name, value) -> put(name, value) }
        }

        return jsonMapper.writeValueAsString(body)
    }

    /** 확정·미리 확인·확정 정보 수정 요청 본문. null인 칸은 넣지 않는다 */
    fun confirmBody(
        bookingIds: List<Any>,
        start: LocalDate?,
        end: LocalDate?,
        targetId: UUID?,
        bookingDate: LocalDate?,
        paymentType: String?,
        items: List<Map<String, Any>>? = null,
    ): String = body(
        bookingIds,
        start?.let { "contractStartDate" to it.toString() },
        end?.let { "contractEndDate" to it.toString() },
        targetId?.let { "contractTargetId" to it.toString() },
        bookingDate?.let { "bookingDate" to it.toString() },
        paymentType?.let { "paymentType" to it },
        items?.let { "items" to it },
    )

    /** 확정 요청의 items 한 건. null인 칸은 넣지 않는다 */
    fun item(
        bookingId: Any,
        unitPrice: Any? = null,
        regionName: String? = null,
        notes: TestNotes = TestNotes(),
    ): Map<String, Any> = buildMap {
        put("bookingId", bookingId.toString())
        unitPrice?.let { put("unitPrice", it) }
        regionName?.let { put("regionName", it) }
        putAll(notesFields(notes))
    }

    /** 글자 칸 수정 요청 본문. null인 칸은 넣지 않는다 */
    fun notesBody(notes: TestNotes): String = jsonMapper.writeValueAsString(notesFields(notes))

    /** 기한 변경 요청 본문. null인 칸은 넣지 않는다 */
    fun holdBody(
        bookingIds: List<Any>,
        noExpiry: Boolean?,
        holdExpiresAt: OffsetDateTime?,
    ): String = body(bookingIds, noExpiry?.let { "noExpiry" to it }, holdExpiresAt?.let { "holdExpiresAt" to it.toString() })

    /** 설정 요청 본문. null인 칸은 넣지 않는다 */
    fun settingBody(noExpiry: Boolean?, days: Int?): String {
        val body = buildMap<String, Any> {
            noExpiry?.let { put("noExpiry", it) }
            days?.let { put("defaultHoldDays", it) }
        }

        return jsonMapper.writeValueAsString(body)
    }

    /** 처리 결과를 요청 순서대로 읽는다. 응답이 성공이어야 한다 */
    fun outcomes(response: HttpResponse<String>): List<ProcessOutcome> {
        api.assertSuccess(response)

        return api.data(response).path("results").toList().map {
            ProcessOutcome(
                bookingId = it.path("bookingId").asString(),
                success = it.path("success").asBoolean(),
                errorCode = textOrNull(it, "errorCode"),
                hasMessage = it.has("message"),
            )
        }
    }

    /** 처리 결과를 (부킹 ID, 오류 코드) 쌍으로 읽는다. 성공은 코드가 null이다 */
    fun codes(response: HttpResponse<String>): List<Pair<String, String?>> = outcomes(response).map { it.bookingId to it.errorCode }

    /** 확정·미리 확인·확정 정보 수정 응답을 읽는다. 응답이 성공이어야 한다 */
    fun reply(response: HttpResponse<String>): ConfirmReply {
        api.assertSuccess(response)
        val data = api.data(response)

        return ConfirmReply(
            confirmed = data.path("confirmed").asBoolean(),
            confirmGroupId = textOrNull(data, "confirmGroupId"),
            items = data.path("items").toList().map { item ->
                ConfirmItemView(
                    bookingId = item.path("bookingId").asString(),
                    arsNo = textOrNull(item, "arsNo"),
                    stopName = textOrNull(item, "stopName"),
                    grade = textOrNull(item, "grade"),
                    unitPrice = wonOrNull(item, "unitPrice"),
                    unitPriceSource = textOrNull(item, "unitPriceSource"),
                    regionName = textOrNull(item, "regionName"),
                )
            },
            failures = data.path("failures").toList().map { failure ->
                ConfirmFailureView(
                    bookingId = failure.path("bookingId").asString(),
                    stopName = textOrNull(failure, "stopName"),
                    errorCode = failure.path("errorCode").asString(),
                    hasMessage = textOrNull(failure, "message")?.isNotBlank() == true,
                    conflicts = failure.path("conflicts").toList().map { conflict ->
                        ConfirmConflictView(
                            contractId = conflict.path("contractId").asString(),
                            contractorName = conflict.path("contractorName").asString(),
                            startDate = conflict.path("startDate").asString(),
                            endDate = conflict.path("endDate").asString(),
                        )
                    },
                )
            },
        )
    }

    /** 확정 응답의 실패를 (부킹 ID, 오류 코드) 쌍으로 요청 순서대로 읽는다 */
    fun failureCodes(response: HttpResponse<String>): List<Pair<String, String>> = reply(response).failures.map { it.bookingId to it.errorCode }

    /** 확정이나 확정 정보 수정에 성공한 응답의 그룹 ID */
    fun confirmedGroup(response: HttpResponse<String>): UUID {
        val reply = reply(response)
        assertThat(reply.confirmed to reply.failures).describedAs(response.body()).isEqualTo(true to emptyList<ConfirmFailureView>())

        return UUID.fromString(checkNotNull(reply.confirmGroupId))
    }

    /** 목록 응답의 부킹들 */
    fun items(response: HttpResponse<String>): List<JsonNode> {
        api.assertSuccess(response)

        return api.data(response).path("items").toList()
    }

    /** 목록 응답의 부킹 ID들 */
    fun ids(response: HttpResponse<String>): List<String> = items(response).map { it.path("bookingId").asString() }

    fun textOrNull(node: JsonNode, name: String): String? = if (node.has(name) && !node.path(name).isNull) node.path(name).asString() else null

    /** 금액 칸을 원 단위 정수로 읽는다. 없으면 null이다 */
    fun wonOrNull(node: JsonNode, name: String): Long? = textOrNull(node, name)?.let { BigDecimal(it).longValueExact() }

    fun encode(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8)

    private fun notesFields(notes: TestNotes): Map<String, String> = buildMap {
        notes.creativeNote?.let { put("creativeNote", it) }
        notes.reportNote?.let { put("reportNote", it) }
        notes.replacementNote?.let { put("replacementNote", it) }
        notes.note?.let { put("note", it) }
    }

    private fun scalars(node: JsonNode): List<String> = when {
        node.isObject || node.isArray -> node.toList().flatMap { scalars(it) }
        node.isNull -> emptyList()
        else -> listOf(node.asString())
    }

    private fun addGradeLine(
        stop: TestStop,
        stopPk: UUID,
        gradeName: String,
    ) {
        val current = GradeTableTable.selectAll().where { GradeTableTable.status eq GradeTableStatus.CURRENT }.firstOrNull()
        val tableId = current?.get(GradeTableTable.id)?.value ?: saveGradeTable(GradeTableStatus.CURRENT)
        val managedId = ManagedStopTable.selectAll().where { ManagedStopTable.stopId eq stopPk }.single()[ManagedStopTable.id].value
        StopGradeTable.insert {
            it[gradeTableId] = tableId
            it[lineNo] = nextLine.incrementAndGet()
            it[standardStopId] = stop.stopId
            it[arsNo] = stop.arsNo
            it[stopName] = stop.name
            it[grade] = gradeName
            it[managedStopId] = managedId
        }
    }

    companion object {

        const val BOOKING_PATH = "/admin/reservation/partner-bookings"
        const val ZONE_PATH = "/admin/sales/zone"

        const val HOME_REGION = "11110"
        const val RIVAL_REGION = "41110"
        const val EMPTY_REGION = "11140"

        const val STOP_PRICE = 123_000L

        const val DIRECT_PRICE = 111_000L

        const val ADVERTISER = "테스트병원"
        const val CONTRACT_MONTHS = 2

        val CONTACT = TestContact("테스트담당", "02-0000-0000", "contact@example.com")

        private const val BUSINESS_NO_LENGTH = 10
        private const val PHONE_DIGITS = 7
        private const val MANAGED_PAGE_SIZE = 100
        private const val NO_DAYS = -1
    }
}
