package com.media.bus.app.support

import com.media.bus.app.web.seedTestRegions
import com.media.bus.iam.port.ReservationPartnerPort
import com.media.bus.iam.port.dto.booking.PartnerBookingCreateCommand
import com.media.bus.iam.port.dto.booking.PartnerBookingCreateInfo
import com.media.bus.iam.sales.entity.SalesAgencyEntity
import com.media.bus.iam.sales.zone.entity.SalesZoneDistrictTable
import com.media.bus.iam.sales.zone.entity.SalesZoneTable
import com.media.bus.reservation.booking.dto.ConfirmTerms
import com.media.bus.reservation.booking.entity.BookingConfirmGroupEntity
import com.media.bus.reservation.booking.entity.BookingConfirmItemEntity
import com.media.bus.reservation.booking.entity.PartnerBookingSettingEntity
import com.media.bus.reservation.booking.entity.PartnerBookingSettingTable
import com.media.bus.reservation.booking.entity.ReservationHistoryEntity
import com.media.bus.reservation.booking.entity.ReservationHistoryTable
import com.media.bus.reservation.booking.entity.enums.BookingAction
import com.media.bus.reservation.booking.entity.enums.BookingActorType
import com.media.bus.reservation.booking.entity.enums.UnitPriceSource
import com.media.bus.reservation.contract.entity.ContractTable
import com.media.bus.reservation.contract.entity.enums.ContractStatus
import com.media.bus.reservation.contract.pricing.PaymentPlan
import com.media.bus.reservation.contracttarget.entity.ContractTargetEntity
import com.media.bus.reservation.reservation.entity.ReservationEntity
import com.media.bus.reservation.reservation.entity.ReservationTable
import com.media.bus.reservation.reservation.entity.enums.BookingChannel
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.slot.StopSlot
import com.media.bus.stop.entity.StopPriceTable
import com.media.bus.stop.grade.entity.enums.GradeTableStatus
import io.github.resilience4j.bulkhead.Bulkhead
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteAll
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.springframework.beans.factory.config.BeanPostProcessor
import tools.jackson.databind.JsonNode
import java.math.BigDecimal
import java.net.URLEncoder
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.*

val KOREA: ZoneId = ZoneId.of("Asia/Seoul")

const val BOOKED_OK = "OK"

/** 오늘(한국 날짜) */
fun koreaToday(): LocalDate = LocalDate.now(KOREA)

/** 그날 0시(한국 시각) */
fun LocalDate.startInKorea(): OffsetDateTime = atStartOfDay(KOREA).toOffsetDateTime()

/** 검색어로 쓸 겹치지 않는 표시. 영문으로 시작해 숫자로만 된 정류장 번호와 ID에는 걸리지 않는다 */
fun newSearchToken(): String = "pb" + UUID.randomUUID().toString().replace("-", "").take(8)

/** 파트너 부킹 테스트의 정류장. pk는 정류장 UUID, standardStopId는 9자리 ID다 */
data class BookingStop(
    val pk: UUID,
    val standardStopId: String,
    val arsNo: String?,
    val name: String,
)

/** 준비할 정류장. region이 없으면 지역 확인 전, grade가 없으면 등급표에 없고, managed가 거짓이면 관리 대상도 아니다. arsNo가 있으면 지어낸 번호 대신 쓴다 */
data class StopSpec(
    val name: String,
    val region: String? = null,
    val grade: String? = "A",
    val managed: Boolean = true,
    val hasArsNo: Boolean = true,
    val arsNo: String? = null,
)

/** 신청 API를 거치지 않고 넣은 파트너 부킹. confirmation은 확정으로 넣었거나 확정 그룹을 남겼을 때만 있다 */
data class InsertedBooking(
    val id: UUID,
    val bookingGroupId: UUID,
    val holdExpiresAt: OffsetDateTime?,
    val confirmation: InsertedConfirmation?,
)

/** 직접 넣은 확정 그룹과 그 계약 대상 */
data class InsertedConfirmation(
    val groupId: UUID,
    val contractTargetId: UUID,
    val contractTargetName: String,
)

/** 직접 넣을 확정 그룹과 줄의 값. 파트너에게 보이면 안 되는 값을 찾기 쉽게 겹치지 않는 값을 쓴다 */
data class ConfirmSpec(
    val target: TargetSpec = TargetSpec(),
    val bookingDate: LocalDate = koreaToday(),
    val contractStartDate: LocalDate = koreaToday().plusDays(30),
    val contractEndDate: LocalDate = koreaToday().plusDays(119),
    val paymentType: PaymentPlan = PaymentPlan.MONTHLY,
    val grade: String = "A",
    val unitPrice: BigDecimal = BigDecimal("1000000"),
    val unitPriceSource: UnitPriceSource = UnitPriceSource.GRADE,
    val regionName: String? = null,
    val creativeNote: String? = null,
    val reportNote: String? = null,
    val replacementNote: String? = null,
    val note: String? = null,
)

/** 부킹에 넣을 담당자 */
data class ContactSpec(
    val contactName: String,
    val contactPhone: String,
    val contactEmail: String,
)

/** 신청 본문의 신청 정보. null인 칸은 본문에서 뺀다 */
data class BookingForm(
    val contractMonths: Int? = 3,
    val advertiserName: String? = "테스트병원",
    val contactName: String? = "테스트담당자",
    val contactPhone: String? = "010-0000-0000",
    val contactEmail: String? = "contact@example.com",
    val memo: String? = null,
) {

    /** 본문에 덧붙일 `,"이름":값` 칸들 */
    fun fields(): String = listOfNotNull(
        contractMonths?.let { "\"contractMonths\":$it" },
        advertiserName?.let { "\"advertiserName\":\"$it\"" },
        contactName?.let { "\"contactName\":\"$it\"" },
        contactPhone?.let { "\"contactPhone\":\"$it\"" },
        contactEmail?.let { "\"contactEmail\":\"$it\"" },
        memo?.let { "\"memo\":\"$it\"" },
    ).joinToString("") { ",$it" }
}

/** 계약 대상에 넣을 값. 파트너에게 보이면 안 되는 칸을 찾기 쉽게 겹치지 않는 값을 쓴다 */
data class TargetSpec(
    val name: String = "테스트대상-${UUID.randomUUID().toString().take(8)}",
    val businessNo: String? = null,
    val address: String? = null,
    val memo: String? = null,
)

/** 저장된 부킹 한 줄 */
data class SavedBookingRow(
    val id: UUID,
    val memberId: UUID,
    val stopId: UUID,
    val status: ReservationStatus,
    val channel: BookingChannel,
    val agencyId: UUID?,
    val bookingGroupId: UUID?,
    val holdExpiresAt: OffsetDateTime?,
    val desiredStartDate: LocalDate,
    val advertiserName: String?,
    val memo: String?,
    val contractMonths: Int?,
    val contactName: String?,
    val contactPhone: String?,
    val contactEmail: String?,
    val confirmGroupId: UUID?,
)

/** 파트너 부킹 테스트의 테이블·역할·지역을 준비하고 판매 구역과 부킹 설정을 비운다. 구역은 같은 기간에 지역이 겹칠 수 없고, 설정이 없어야 기본(만료 없음)이다 */
fun PartnerApiFixture.prepareBookingTables() {
    prepareTables()
    inTransaction {
        seedTestRegions()
        SalesZoneDistrictTable.deleteAll()
        SalesZoneTable.deleteAll()
        PartnerBookingSettingTable.deleteAll()
    }
}

/** 기본 유지 기간을 [days]일로 정한 채 [block]을 실행하고 끝나면 설정을 지운다 */
fun <T> PartnerApiFixture.withDefaultHoldDays(days: Int, block: () -> T): T {
    inTransaction {
        PartnerBookingSettingTable.deleteAll()
        PartnerBookingSettingEntity.create(days, null, OffsetDateTime.now(KOREA))
    }

    try {
        return block()
    } finally {
        inTransaction { PartnerBookingSettingTable.deleteAll() }
    }
}

/** 등급표와 관리 대상을 비우고 정류장들을 저장한 뒤 등급이 있는 것만 적용 중인 등급표 하나에 넣는다. 트랜잭션 안에서 부른다 */
fun saveStops(vararg specs: StopSpec): List<BookingStop> {
    clearGradeTables()
    val saved = specs.map { spec ->
        val made = newTestStop(spec.name)
        val stop = if (spec.hasArsNo) made.copy(arsNo = spec.arsNo ?: made.arsNo) else made.copy(arsNo = null)
        val pk = stop.save()
        if (spec.managed) saveManagedStop(pk, region = spec.region)
        stop to BookingStop(pk, stop.stopId, stop.arsNo, stop.name)
    }
    val graded = specs.zip(saved).mapNotNull { (spec, stop) -> spec.grade?.let { stop.first to it } }
    saveGradeTable(GradeTableStatus.CURRENT, *graded.toTypedArray())

    return saved.map { it.second }
}

/** 계약 대상을 넣는다. 트랜잭션 안에서 부른다 */
fun insertContractTarget(spec: TargetSpec = TargetSpec()): UUID =
    ContractTargetEntity.create(spec.name, spec.businessNo, spec.address, spec.memo, UUID.randomUUID()).id.value

/** 신청 API를 거치지 않고 부킹과 신청 이력을 넣는다. holdExpiresAt이 null이면 만료 없음이다. 확정이면 계약 대상과 확정 그룹·줄도 넣고 만료 일시를 비운다. keepConfirmGroup이 참이면 확정이 아니어도 확정 그룹을 남긴다(되돌린 부킹). 트랜잭션 안에서 부른다 */
fun insertPartnerBooking(
    agencyId: UUID,
    stop: BookingStop,
    status: ReservationStatus = ReservationStatus.PENDING,
    requesterId: UUID = UUID.randomUUID(),
    desiredStartDate: LocalDate = koreaToday().plusDays(30),
    advertiserName: String? = null,
    memo: String? = null,
    holdExpiresAt: OffsetDateTime? = OffsetDateTime.now(KOREA).plusDays(7),
    contractMonths: Int? = null,
    contact: ContactSpec? = null,
    confirm: ConfirmSpec = ConfirmSpec(),
    keepConfirmGroup: Boolean = false,
): InsertedBooking {
    val now = OffsetDateTime.now(KOREA)
    val groupId = UUID.randomUUID()
    val booking = ReservationEntity.create(
        memberId = requesterId,
        stopId = stop.pk,
        slotNo = StopSlot.DEFAULT_NO,
        consultationRequestedAt = now,
        desiredContractStartDate = desiredStartDate,
        holdExpiresAt = holdExpiresAt,
        stopName = stop.name,
        arsNo = stop.arsNo,
        channel = BookingChannel.PARTNER,
        agencyId = agencyId,
        bookingGroupId = groupId,
        advertiserName = advertiserName,
        requestMemo = memo,
        contractMonths = contractMonths,
        contactName = contact?.contactName,
        contactPhone = contact?.contactPhone,
        contactEmail = contact?.contactEmail,
    )
    ReservationHistoryEntity.create(
        booking,
        BookingAction.REQUESTED,
        null,
        ReservationStatus.PENDING,
        BookingActorType.PARTNER,
        requesterId,
        null,
        holdExpiresAt,
    )

    val confirmed = status == ReservationStatus.CONFIRMED
    val confirmation = if (confirmed || keepConfirmGroup) insertConfirmation(agencyId, booking.id.value, stop, confirm) else null
    val savedHold = holdExpiresAt.takeIf { status.holdsSlot && !confirmed }

    if (status != ReservationStatus.PENDING || confirmation != null) {
        ReservationTable.update({ ReservationTable.id eq booking.id.value }) {
            it[ReservationTable.status] = status
            it[ReservationTable.holdExpiresAt] = savedHold
            it[confirmGroupId] = confirmation?.groupId
        }
    }

    return InsertedBooking(booking.id.value, groupId, savedHold, confirmation)
}

private fun insertConfirmation(
    agencyId: UUID,
    bookingId: UUID,
    stop: BookingStop,
    spec: ConfirmSpec,
): InsertedConfirmation {
    val targetId = insertContractTarget(spec.target)
    val group = BookingConfirmGroupEntity.create(
        agencyId,
        ConfirmTerms(targetId, spec.bookingDate, spec.contractStartDate, spec.contractEndDate, spec.paymentType),
        UUID.randomUUID(),
        null,
    )
    BookingConfirmItemEntity.create(
        group.id.value,
        bookingId,
        stop.standardStopId,
        stop.arsNo,
        stop.name,
        spec.grade,
        spec.unitPrice,
        spec.unitPriceSource,
        spec.regionName,
        spec.creativeNote,
        spec.reportNote,
        spec.replacementNote,
        spec.note,
        UUID.randomUUID(),
    )

    return InsertedConfirmation(group.id.value, targetId, spec.target.name)
}

/** 일반 회원 예약을 넣는다. 트랜잭션 안에서 부른다 */
fun insertMemberReservation(stop: BookingStop): UUID {
    val now = OffsetDateTime.now(KOREA)

    return ReservationEntity.create(
        UUID.randomUUID(),
        stop.pk,
        StopSlot.DEFAULT_NO,
        now,
        koreaToday().plusDays(30),
        now.plusDays(7),
        stop.name,
        stop.arsNo,
    ).id.value
}

/** 계약을 넣고 ID를 돌려준다. 기간은 시작을 포함하고 끝을 포함하지 않는다. 트랜잭션 안에서 부른다 */
fun insertContract(
    stop: BookingStop,
    start: OffsetDateTime,
    end: OffsetDateTime,
    status: ContractStatus = ContractStatus.ACTIVE,
    name: String = "테스트 계약",
): UUID {
    val contractId = UUID.randomUUID()
    ContractTable.insert {
        it[id] = contractId
        it[stopId] = stop.pk
        it[contractName] = name
        it[this.status] = status
        it[contractStartDate] = start
        it[contractEndDate] = end
    }

    return contractId
}

/** 정류장 단가를 넣는다. 트랜잭션 안에서 부른다 */
fun insertStopPrice(stop: BookingStop, unitPrice: BigDecimal) {
    StopPriceTable.insert {
        it[stopId] = stop.pk
        it[this.unitPrice] = unitPrice
        it[registeredById] = UUID.randomUUID()
    }
}

/** 만료 시각이 지났지만 아직 정리되지 않은 상태로 만든다. 트랜잭션 안에서 부른다 */
fun passHold(bookingId: UUID) {
    ReservationTable.update({ ReservationTable.id eq bookingId }) { it[holdExpiresAt] = OffsetDateTime.now(KOREA).minusMinutes(1) }
}

/** 트랜잭션 안에서 부른다 */
fun bookingRow(bookingId: UUID): SavedBookingRow = ReservationTable.selectAll().where { ReservationTable.id eq bookingId }.single().toSavedRow()

/** 정류장에 저장된 모든 예약·부킹. 트랜잭션 안에서 부른다 */
fun bookingsOn(stop: BookingStop): List<SavedBookingRow> =
    ReservationTable.selectAll().where { ReservationTable.stopId eq stop.pk }.map { it.toSavedRow() }

/** 회사의 모든 부킹. 트랜잭션 안에서 부른다 */
fun bookingsOf(agencyId: UUID): List<SavedBookingRow> =
    ReservationTable.selectAll().where { ReservationTable.agencyId eq agencyId }.map { it.toSavedRow() }

/** 부킹 이력의 동작과 처리한 계정. 트랜잭션 안에서 부른다 */
fun historyActors(bookingId: UUID): List<Pair<BookingAction, UUID?>> =
    ReservationHistoryTable.selectAll()
        .where { ReservationHistoryTable.reservationId eq bookingId }
        .map { it[ReservationHistoryTable.action] to it[ReservationHistoryTable.actorId] }

private fun ResultRow.toSavedRow() = SavedBookingRow(
    id = this[ReservationTable.id].value,
    memberId = this[ReservationTable.memberId],
    stopId = this[ReservationTable.stopId],
    status = this[ReservationTable.status],
    channel = this[ReservationTable.channel],
    agencyId = this[ReservationTable.agencyId],
    bookingGroupId = this[ReservationTable.bookingGroupId],
    holdExpiresAt = this[ReservationTable.holdExpiresAt],
    desiredStartDate = this[ReservationTable.desiredContractStartDate],
    advertiserName = this[ReservationTable.advertiserName],
    memo = this[ReservationTable.requestMemo],
    contractMonths = this[ReservationTable.contractMonths],
    contactName = this[ReservationTable.contactName],
    contactPhone = this[ReservationTable.contactPhone],
    contactEmail = this[ReservationTable.contactEmail],
    confirmGroupId = this[ReservationTable.confirmGroupId],
)

/** 회사 이름 */
fun PartnerApiFixture.agencyName(agencyId: UUID): String = inTransaction { SalesAgencyEntity[agencyId].name }

/** 판매 구역을 관리자 API로 만들고 오늘부터 지역을 배정한다 */
fun PartnerApiFixture.saveZone(
    zoneType: String,
    agencyId: UUID?,
    vararg regionCodes: String,
) {
    val admin = admin()
    val agency = agencyId?.let { ",\"agencyId\":\"$it\"" }.orEmpty()
    val name = "구역-${UUID.randomUUID().toString().take(8)}"
    val created = send("POST", "/admin/sales/zone", admin.headers, """{"name":"$name","zoneType":"$zoneType"$agency}""")
    assertSuccess(created)
    val zoneId = data(created).path("id").asString()
    val codes = regionCodes.joinToString { "\"$it\"" }
    assertSuccess(
        send("POST", "/admin/sales/zone/$zoneId/districts", admin.headers, """{"regionCodes":[$codes],"effectiveFrom":"${koreaToday()}"}"""),
    )
}

/** 이름을 정해 파트너 계정을 만들고 첫 비밀번호를 바꾼 뒤 다시 로그인한 세션을 돌려준다 */
fun PartnerApiFixture.readyPartnerNamed(agencyId: UUID, memberName: String): LoggedIn {
    val loginId = newLoginId()
    val created = send("POST", accountsPath(agencyId), admin().headers, accountBody(loginId, memberName = memberName))
    assertSuccess(created)
    val member = SavedMember(UUID.fromString(data(created).path("memberId").asString()), loginId, emailOf(loginId), PartnerApiFixture.PASSWORD)
    assertSuccess(changePassword(logInAsAdminSite(member), member.password, PartnerApiFixture.CHANGED_PASSWORD))
    val changed = member.copy(password = PartnerApiFixture.CHANGED_PASSWORD)

    return LoggedIn(changed, logInAsAdminSite(changed))
}

fun PartnerApiFixture.partnerMe(headers: Map<String, String>): HttpResponse<String> = send("GET", "/partner/me", headers)

/** 정류장 검색. 한 페이지에 100건까지 받는다. extra는 `&이름=값`으로 덧붙일 쿼리다 */
fun PartnerApiFixture.searchStops(
    headers: Map<String, String>,
    keyword: String,
    startDate: LocalDate,
    extra: String = "",
): HttpResponse<String> = send("GET", "/partner/stops?keyword=${encode(keyword)}&startDate=$startDate&size=100$extra", headers)

/** 부킹 현황판. 한 페이지에 100건까지 받는다 */
fun PartnerApiFixture.bookingBoard(
    headers: Map<String, String>,
    keyword: String,
    extra: String = "",
): HttpResponse<String> = send("GET", "/partner/booking-board?keyword=${encode(keyword)}&size=100$extra", headers)

/** 부킹 신청. form은 신청 정보(기본은 모두 채움), extraFields는 `,"이름":값`으로 본문에 덧붙일 칸이다 */
fun PartnerApiFixture.requestBookings(
    headers: Map<String, String>,
    stopIds: List<UUID>,
    desiredStartDate: LocalDate,
    extraFields: String = "",
    form: BookingForm = BookingForm(),
): HttpResponse<String> {
    val ids = stopIds.joinToString { "\"$it\"" }

    return send(
        "POST",
        "/partner/bookings",
        headers,
        """{"stopIds":[$ids],"desiredStartDate":"$desiredStartDate"${form.fields()}$extraFields}""",
    )
}

/** 정류장 확인. code는 그대로 쿼리에 넣는다. extra는 `&이름=값`으로 덧붙일 쿼리다 */
fun PartnerApiFixture.checkStop(
    headers: Map<String, String>,
    code: String,
    startDate: LocalDate,
    extra: String = "",
): HttpResponse<String> = send("GET", "/partner/stops/check?code=${encode(code)}&startDate=$startDate$extra", headers)

/** 우리 회사 부킹 목록. 한 페이지에 100건까지 받는다 */
fun PartnerApiFixture.myBookings(headers: Map<String, String>, extra: String = ""): HttpResponse<String> =
    send("GET", "/partner/bookings?size=100$extra", headers)

fun PartnerApiFixture.bookingDetail(headers: Map<String, String>, bookingId: UUID): HttpResponse<String> =
    send("GET", "/partner/bookings/$bookingId", headers)

fun PartnerApiFixture.cancelBooking(headers: Map<String, String>, bookingId: UUID): HttpResponse<String> =
    send("DELETE", "/partner/bookings/$bookingId", headers)

/** 목록 응답의 items */
fun PartnerApiFixture.items(response: HttpResponse<String>): List<JsonNode> = data(response).path("items").toList()

/** 정류장 검색 결과의 정류장별 상태 */
fun PartnerApiFixture.statesOf(response: HttpResponse<String>): Map<UUID, String> =
    items(response).associate { it.uuid("stopId") to it.path("state").asString() }

/** 신청 결과를 요청 순서대로 (정류장, 성공이면 [BOOKED_OK] 아니면 실패 코드)로 바꾼다 */
fun PartnerApiFixture.outcomes(response: HttpResponse<String>): List<Pair<UUID, String>> =
    data(response).path("results").toList().map {
        it.uuid("stopId") to if (it.path("success").asBoolean()) BOOKED_OK else it.path("errorCode").asString()
    }

fun JsonNode.names(): Set<String> = propertyNames().toSet()

fun JsonNode.uuid(name: String): UUID = UUID.fromString(path(name).asString())

/** DB 자리를 모두 차지한 채 [block]을 실행하고 끝나면 자리를 돌려준다 */
fun <T> Bulkhead.whileFull(block: () -> T): T {
    val held = generateSequence { tryAcquirePermission().takeIf { it } }.count()

    try {
        return block()
    } finally {
        repeat(held) { releasePermission() }
    }
}

/** iam이 reservation에 신청을 넘기는 포트 호출을 감싼다. 테스트가 [around]를 정하면 그 안에서 실제 호출을 한다 */
class PartnerPortCreateHook : BeanPostProcessor {

    @Volatile
    var around: ((() -> PartnerBookingCreateInfo) -> PartnerBookingCreateInfo)? = null

    override fun postProcessAfterInitialization(bean: Any, beanName: String): Any =
        if (bean is ReservationPartnerPort) HookedReservationPartnerPort(bean, this) else bean
}

/** 신청만 [PartnerPortCreateHook]을 거치고 나머지는 그대로 넘기는 포트 */
private class HookedReservationPartnerPort(
    private val delegate: ReservationPartnerPort,
    private val hook: PartnerPortCreateHook,
) : ReservationPartnerPort by delegate {

    override fun create(command: PartnerBookingCreateCommand): PartnerBookingCreateInfo =
        hook.around?.invoke { delegate.create(command) } ?: delegate.create(command)
}

private fun encode(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8)
