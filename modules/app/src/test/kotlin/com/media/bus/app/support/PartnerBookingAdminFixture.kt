package com.media.bus.app.support

import com.media.bus.app.web.seedTestRegions
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.iam.member.entity.MemberEntity
import com.media.bus.iam.sales.entity.SalesAgencyEntity
import com.media.bus.iam.sales.zone.entity.SalesZoneDistrictTable
import com.media.bus.iam.sales.zone.entity.SalesZoneTable
import com.media.bus.reservation.booking.dto.CreatePartnerBookingCommand
import com.media.bus.reservation.booking.entity.ReservationHistoryTable
import com.media.bus.reservation.booking.service.PartnerBookingFacade
import com.media.bus.reservation.contract.entity.ContractTable
import com.media.bus.reservation.contract.entity.enums.ContractStatus
import com.media.bus.reservation.reservation.entity.ReservationTable
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.reservation.service.ReservationFacade
import com.media.bus.stop.grade.entity.GradeTableTable
import com.media.bus.stop.grade.entity.ManagedStopTable
import com.media.bus.stop.grade.entity.StopGradeTable
import com.media.bus.stop.grade.entity.enums.GradeTableStatus
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteAll
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.springframework.context.ApplicationContext
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.net.URLEncoder
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.*
import java.util.concurrent.atomic.AtomicInteger

val KST: ZoneId = ZoneId.of("Asia/Seoul")

/** 부킹 관리 테스트가 만든 관리 대상 정류장 */
data class BookingStop(
    val id: UUID,
    val stop: TestStop,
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

/** 부킹 한 건의 상태, 만료 일시, 이력 수 */
data class BookingSnapshot(
    val status: ReservationStatus,
    val holdExpiresAt: OffsetDateTime?,
    val historyCount: Long,
)

/** 처리 결과의 한 건 */
data class ProcessOutcome(
    val bookingId: String,
    val success: Boolean,
    val errorCode: String?,
    val hasMessage: Boolean,
)

/** 부킹 관리 API 테스트의 준비 데이터와 요청. 부킹은 reservation의 PartnerBookingFacade로 신청하고 정류장·등급·구역은 DB와 관리자 API로 만든다 */
class PartnerBookingAdminFixture(
    val api: PartnerApiFixture,
    private val context: ApplicationContext,
) {

    val token: String = UUID.randomUUID().toString().take(8)

    val bookings: PartnerBookingFacade get() = context.getBean(PartnerBookingFacade::class.java)

    private val reservations: ReservationFacade get() = context.getBean(ReservationFacade::class.java)
    private val jsonMapper: JsonMapper get() = context.getBean(JsonMapper::class.java)
    private val zoneAdmin by lazy { api.admin() }
    private val nextLine = AtomicInteger()
    private val nextStop = AtomicInteger()

    /** 테이블을 만들고 등급표와 판매 구역을 비운다. 적용 중인 등급표와 지역 배정은 DB에 하나씩만 있어야 해서 테스트마다 비운다 */
    fun prepare() {
        api.prepareTables()
        api.inTransaction {
            seedTestRegions()
            clearGradeTables()
            SalesZoneDistrictTable.deleteAll()
            SalesZoneTable.deleteAll()
        }
    }

    fun today(): LocalDate = LocalDate.now(KST)

    /** 그날 0시(한국 시각) */
    fun startOf(date: LocalDate): OffsetDateTime = date.atStartOfDay(KST).toOffsetDateTime()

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

    /** 관리 대상 정류장을 만든다. grade가 없으면 등급표에 넣지 않고, region이 없으면 지역을 모르는 정류장이다 */
    fun stop(region: String? = HOME_REGION, grade: String? = "SA"): BookingStop = api.inTransaction {
        val stop = newTestStop("테스트 정류장 $token-${nextStop.incrementAndGet()}")
        val id = stop.save(longitude = "126.9123456", latitude = "37.5123456")
        saveManagedStop(id, region = region)
        if (grade != null) addGradeLine(stop, id, grade)
        BookingStop(id, stop)
    }

    /** 적용 중인 등급표에서 정류장의 줄을 지워 등급이 없는 정류장으로 만든다 */
    fun removeGrade(vararg stops: BookingStop) = api.inTransaction {
        stops.forEach { target -> StopGradeTable.deleteWhere { StopGradeTable.standardStopId eq target.stop.stopId } }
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

    /** 한 번에 신청하고 정류장 순서대로 부킹 ID를 돌려준다. 모두 성공해야 한다 */
    fun book(
        agencyId: UUID,
        requesterId: UUID,
        vararg stops: BookingStop,
        startDate: LocalDate = today().plusDays(30),
        advertiserName: String? = null,
        memo: String? = null,
    ): List<UUID> {
        val command = CreatePartnerBookingCommand(agencyId, requesterId, stops.map { it.id }, startDate, advertiserName, memo)
        val items = bookings.create(command).items
        assertThat(items.map { it.errorCode }).describedAs("부킹 준비").containsOnlyNulls()

        return items.map { checkNotNull(it.bookingId) }
    }

    /** reservation 모듈로 바로 승인한다. 준비용이라 구역과 등급을 보지 않고 감사 로그도 남지 않는다 */
    fun approveDirectly(vararg bookingIds: UUID) = bookingIds.forEach { bookings.approve(UUID.randomUUID(), it, null) }

    /** 만료 시각을 지나게 하고 만료 정리를 돌린다 */
    fun expire(bookingId: UUID) {
        setHoldExpiresAt(bookingId, OffsetDateTime.now(KST).minusMinutes(1))
        reservations.expireOverdueHolds()
    }

    /** 계약을 바로 넣는다. 기간은 시작을 포함하고 끝을 포함하지 않는다 */
    fun contract(
        stop: BookingStop,
        start: OffsetDateTime,
        end: OffsetDateTime,
    ) = api.inTransaction {
        ContractTable.insert {
            it[id] = UUID.randomUUID()
            it[stopId] = stop.id
            it[contractName] = "테스트 계약"
            it[status] = ContractStatus.ACTIVE
            it[contractStartDate] = start
            it[contractEndDate] = end
        }
    }

    fun setCreatedAt(bookingId: UUID, at: OffsetDateTime) =
        api.inTransaction { ReservationTable.update({ ReservationTable.id eq bookingId }) { it[createdAt] = at } }

    fun setDesiredStartDate(bookingId: UUID, date: LocalDate) =
        api.inTransaction { ReservationTable.update({ ReservationTable.id eq bookingId }) { it[desiredContractStartDate] = date } }

    fun setHoldExpiresAt(bookingId: UUID, at: OffsetDateTime) =
        api.inTransaction { ReservationTable.update({ ReservationTable.id eq bookingId }) { it[holdExpiresAt] = at } }

    fun groupOf(bookingId: UUID): UUID = api.inTransaction {
        checkNotNull(ReservationTable.selectAll().where { ReservationTable.id eq bookingId }.single()[ReservationTable.bookingGroupId])
    }

    fun snapshot(bookingId: UUID): BookingSnapshot = api.inTransaction {
        val row = ReservationTable.selectAll().where { ReservationTable.id eq bookingId }.single()
        val historyCount = ReservationHistoryTable.selectAll().where { ReservationHistoryTable.reservationId eq bookingId }.count()
        BookingSnapshot(row[ReservationTable.status], row[ReservationTable.holdExpiresAt], historyCount)
    }

    fun statusOf(bookingId: UUID): ReservationStatus = snapshot(bookingId).status

    fun list(headers: Map<String, String>, query: String = ""): HttpResponse<String> = api.send("GET", "$BOOKING_PATH$query", headers)

    fun detail(headers: Map<String, String>, bookingId: Any): HttpResponse<String> = api.send("GET", "$BOOKING_PATH/$bookingId", headers)

    fun approve(
        headers: Map<String, String>,
        bookingIds: List<Any>,
        reason: String? = null,
    ): HttpResponse<String> = process(headers, "approve", body(bookingIds, reason?.let { "reason" to it }))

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

    fun extend(
        headers: Map<String, String>,
        bookingIds: List<Any>,
        holdExpiresAt: OffsetDateTime,
    ): HttpResponse<String> = process(headers, "extend", body(bookingIds, "holdExpiresAt" to holdExpiresAt.toString()))

    /** 처리 API에 본문을 그대로 보낸다 */
    fun process(
        headers: Map<String, String>,
        action: String,
        body: String,
    ): HttpResponse<String> = api.send("POST", "$BOOKING_PATH/$action", headers, body)

    fun body(bookingIds: List<Any>, vararg fields: Pair<String, String>?): String {
        val body = buildMap<String, Any> {
            put("bookingIds", bookingIds.map { it.toString() })
            fields.filterNotNull().forEach { (name, value) -> put(name, value) }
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

    /** 목록 응답의 부킹들 */
    fun items(response: HttpResponse<String>): List<JsonNode> {
        api.assertSuccess(response)

        return api.data(response).path("items").toList()
    }

    /** 목록 응답의 부킹 ID들 */
    fun ids(response: HttpResponse<String>): List<String> = items(response).map { it.path("bookingId").asString() }

    fun textOrNull(node: JsonNode, name: String): String? = if (node.has(name)) node.path(name).asString() else null

    fun encode(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8)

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
    }
}
