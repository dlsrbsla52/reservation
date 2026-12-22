package com.media.bus.app.support

import com.media.bus.app.web.seedTestRegions
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.iam.audit.entity.AuditLogTable
import com.media.bus.iam.audit.entity.enumerated.AuditActorType
import com.media.bus.iam.audit.entity.enumerated.AuditResult
import com.media.bus.iam.member.entity.MemberEntity
import com.media.bus.iam.sales.entity.SalesAgencyEntity
import com.media.bus.iam.sales.zone.entity.SalesZoneDistrictTable
import com.media.bus.iam.sales.zone.entity.SalesZoneTable
import com.media.bus.reservation.booking.dto.ApprovalResult
import com.media.bus.reservation.booking.dto.ApproveBookingsCommand
import com.media.bus.reservation.booking.dto.CreatePartnerBookingCommand
import com.media.bus.reservation.booking.entity.BookingApprovalGroupTable
import com.media.bus.reservation.booking.entity.PartnerBookingSettingEntity
import com.media.bus.reservation.booking.entity.PartnerBookingSettingTable
import com.media.bus.reservation.booking.entity.ReservationHistoryTable
import com.media.bus.reservation.booking.entity.enums.BookingAction
import com.media.bus.reservation.booking.service.PartnerBookingFacade
import com.media.bus.reservation.contract.entity.ContractTable
import com.media.bus.reservation.contract.entity.enums.ContractStatus
import com.media.bus.reservation.contracttarget.entity.ContractTargetEntity
import com.media.bus.reservation.contracttarget.entity.ContractTargetTable
import com.media.bus.reservation.contracttarget.entity.enums.ContractTargetStatus
import com.media.bus.reservation.reservation.entity.ReservationEntity
import com.media.bus.reservation.reservation.entity.ReservationTable
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.reservation.service.ReservationFacade
import com.media.bus.reservation.slot.StopSlot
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

/** 테스트가 만든 계약 대상 */
data class TestTarget(
    val id: UUID,
    val name: String,
    val businessNo: String,
    val address: String,
    val memo: String,
)

/** 부킹 한 건의 상태, 만료 일시, 승인 그룹, 이력 수 */
data class BookingSnapshot(
    val status: ReservationStatus,
    val holdExpiresAt: OffsetDateTime?,
    val approvalGroupId: UUID?,
    val historyCount: Long,
)

/** 처리 결과의 한 건 */
data class ProcessOutcome(
    val bookingId: String,
    val success: Boolean,
    val errorCode: String?,
    val hasMessage: Boolean,
)

/** 승인·미리 확인·승인 정보 수정 응답 */
data class ApprovalReply(
    val approved: Boolean,
    val approvalGroupId: String?,
    val failures: List<ApprovalFailureView>,
)

/** 승인하지 못한 부킹 한 건 */
data class ApprovalFailureView(
    val bookingId: String,
    val stopName: String?,
    val errorCode: String,
    val hasMessage: Boolean,
    val conflicts: List<ApprovalConflictView>,
)

/** 승인 기간과 겹친 계약 한 건 */
data class ApprovalConflictView(
    val contractId: String,
    val contractorName: String,
    val startDate: String,
    val endDate: String,
)

/** 승인 그룹 행의 값 */
data class GroupRow(
    val agencyId: UUID,
    val contractTargetId: UUID,
    val contractStartDate: LocalDate,
    val contractEndDate: LocalDate,
    val approvedBy: UUID,
    val reason: String?,
    val previousGroupId: UUID?,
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

/** 부킹 관리 API 테스트의 준비 데이터와 요청. 부킹은 reservation의 PartnerBookingFacade로 신청하고 정류장·등급·구역·계약 대상은 DB와 관리자 API로 만든다 */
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

    /** 테이블을 만들고 등급표와 판매 구역과 부킹 설정을 비운다. 적용 중인 등급표, 지역 배정, 설정은 DB에 하나씩만 있어야 해서 테스트마다 비운다 */
    fun prepare() {
        api.prepareTables()
        api.inTransaction {
            seedTestRegions()
            clearGradeTables()
            SalesZoneDistrictTable.deleteAll()
            SalesZoneTable.deleteAll()
            PartnerBookingSettingTable.deleteAll()
        }
    }

    fun today(): LocalDate = LocalDate.now(KST)

    /** 그날 0시(한국 시각) */
    fun startOf(date: LocalDate): OffsetDateTime = date.atStartOfDay(KST).toOffsetDateTime()

    /** 따로 정하지 않은 승인의 시작일. 신청의 기본 희망 시작일과 같다 */
    fun periodStart(): LocalDate = today().plusDays(30)

    /** 따로 정하지 않은 승인의 종료일 */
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

    /** reservation 모듈로 바로 한 그룹으로 승인하고 그룹 ID를 돌려준다. 준비용이라 거래 중지·구역·등급을 보지 않고 감사 로그도 남지 않는다 */
    fun approveDirectly(
        vararg bookingIds: UUID,
        start: LocalDate = periodStart(),
        end: LocalDate = periodEnd(),
        targetId: UUID = defaultTarget.id,
    ): UUID {
        val result = bookings.approve(UUID.randomUUID(), ApproveBookingsCommand(bookingIds.toList(), start, end, targetId, null))
        assertThat(result).describedAs("승인 준비").isInstanceOf(ApprovalResult.Approved::class.java)

        return checkNotNull((result as ApprovalResult.Approved).groupId)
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
        stop: BookingStop,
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

    /** 승인 그룹의 기간을 바로 바꾼다(종료일이 지난 그룹 준비용) */
    fun setGroupPeriod(
        groupId: UUID,
        start: LocalDate,
        end: LocalDate,
    ) = api.inTransaction {
        BookingApprovalGroupTable.update({ BookingApprovalGroupTable.id eq groupId }) {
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
        BookingSnapshot(row[ReservationTable.status], row[ReservationTable.holdExpiresAt], row[ReservationTable.approvalGroupId], historyCount)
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
        val row = BookingApprovalGroupTable.selectAll().where { BookingApprovalGroupTable.id eq groupId }.single()
        GroupRow(
            agencyId = row[BookingApprovalGroupTable.agencyId],
            contractTargetId = row[BookingApprovalGroupTable.contractTargetId],
            contractStartDate = row[BookingApprovalGroupTable.contractStartDate],
            contractEndDate = row[BookingApprovalGroupTable.contractEndDate],
            approvedBy = row[BookingApprovalGroupTable.approvedBy],
            reason = row[BookingApprovalGroupTable.reason],
            previousGroupId = row[BookingApprovalGroupTable.previousGroupId],
        )
    }

    /** 회사의 승인 그룹 수 */
    fun groupCount(agencyId: UUID): Long =
        api.inTransaction { BookingApprovalGroupTable.selectAll().where { BookingApprovalGroupTable.agencyId eq agencyId }.count() }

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

    fun approve(
        headers: Map<String, String>,
        bookingIds: List<Any>,
        reason: String? = null,
        start: LocalDate = periodStart(),
        end: LocalDate = periodEnd(),
        targetId: UUID = defaultTarget.id,
    ): HttpResponse<String> = process(headers, "approve", approvalBody(bookingIds, start, end, targetId, reason))

    fun check(
        headers: Map<String, String>,
        bookingIds: List<Any>,
        start: LocalDate = periodStart(),
        end: LocalDate = periodEnd(),
        targetId: UUID = defaultTarget.id,
    ): HttpResponse<String> = process(headers, "approve/check", approvalBody(bookingIds, start, end, targetId))

    fun updateApproval(
        headers: Map<String, String>,
        bookingIds: List<Any>,
        start: LocalDate,
        end: LocalDate,
        targetId: UUID = defaultTarget.id,
    ): HttpResponse<String> = process(headers, "approval/update", approvalBody(bookingIds, start, end, targetId))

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

    /** 승인 요청 본문. null인 칸은 넣지 않는다 */
    fun approvalBody(
        bookingIds: List<Any>,
        start: LocalDate?,
        end: LocalDate?,
        targetId: UUID?,
        reason: String? = null,
    ): String = body(
        bookingIds,
        start?.let { "contractStartDate" to it.toString() },
        end?.let { "contractEndDate" to it.toString() },
        targetId?.let { "contractTargetId" to it.toString() },
        reason?.let { "reason" to it },
    )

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

    /** 승인·미리 확인·승인 정보 수정 응답을 읽는다. 응답이 성공이어야 한다 */
    fun reply(response: HttpResponse<String>): ApprovalReply {
        api.assertSuccess(response)
        val data = api.data(response)

        return ApprovalReply(
            approved = data.path("approved").asBoolean(),
            approvalGroupId = textOrNull(data, "approvalGroupId"),
            failures = data.path("failures").toList().map { failure ->
                ApprovalFailureView(
                    bookingId = failure.path("bookingId").asString(),
                    stopName = textOrNull(failure, "stopName"),
                    errorCode = failure.path("errorCode").asString(),
                    hasMessage = textOrNull(failure, "message")?.isNotBlank() == true,
                    conflicts = failure.path("conflicts").toList().map { conflict ->
                        ApprovalConflictView(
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

    /** 승인 응답의 실패를 (부킹 ID, 오류 코드) 쌍으로 요청 순서대로 읽는다 */
    fun failureCodes(response: HttpResponse<String>): List<Pair<String, String>> = reply(response).failures.map { it.bookingId to it.errorCode }

    /** 승인에 성공한 응답의 그룹 ID */
    fun approvedGroup(response: HttpResponse<String>): UUID {
        val reply = reply(response)
        assertThat(reply.approved to reply.failures).describedAs(response.body()).isEqualTo(true to emptyList<ApprovalFailureView>())

        return UUID.fromString(checkNotNull(reply.approvalGroupId))
    }

    /** 목록 응답의 부킹들 */
    fun items(response: HttpResponse<String>): List<JsonNode> {
        api.assertSuccess(response)

        return api.data(response).path("items").toList()
    }

    /** 목록 응답의 부킹 ID들 */
    fun ids(response: HttpResponse<String>): List<String> = items(response).map { it.path("bookingId").asString() }

    fun textOrNull(node: JsonNode, name: String): String? = if (node.has(name) && !node.path(name).isNull) node.path(name).asString() else null

    fun encode(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8)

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

        private const val BUSINESS_NO_LENGTH = 10
        private const val NO_DAYS = -1
    }
}
