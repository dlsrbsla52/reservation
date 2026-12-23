package com.media.bus.app.security

import com.media.bus.app.support.TestStop
import com.media.bus.app.support.clearGradeTables
import com.media.bus.app.support.createAdminTestTables
import com.media.bus.app.support.newTestStop
import com.media.bus.app.support.save
import com.media.bus.app.support.saveGradeTable
import com.media.bus.app.support.saveManagedStop
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.app.web.logIn
import com.media.bus.common.result.type.CommonResult
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.entity.AuditLogTable
import com.media.bus.reservation.contract.entity.ContractTable
import com.media.bus.reservation.contract.entity.enums.ContractStatus
import com.media.bus.reservation.reservation.entity.ReservationTable
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.stop.grade.entity.enums.GradeTableStatus
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.session.FindByIndexNameSessionRepository
import org.springframework.session.MapSession
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.math.BigDecimal
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.*

/** 기존 판매분 미리보기·넣기 관리 API의 판정·응답 칸·권한·감사 기록을 실제 요청과 DB(H2)로 확인한다 */
@BusAppContextTest
@DisplayName("기존 판매분 관리 API")
class ExistingSaleAdminApiSpecTest {

    @Autowired
    private lateinit var sessionRepository: FindByIndexNameSessionRepository<MapSession>

    @Autowired
    private lateinit var transactionManager: PlatformTransactionManager

    @Autowired
    private lateinit var jsonMapper: JsonMapper

    @Value("\${local.server.port}")
    private var port: Int = 0

    private val http = HttpClient.newHttpClient()
    private val adminId = UUID.randomUUID()
    private val token = UUID.randomUUID().toString().take(8)
    private val master by lazy { logIn(MemberType.ADMIN_MASTER) }
    private val today = LocalDate.now(KST)
    private val endDate = today.plusDays(30)

    @BeforeEach
    fun setUp() {
        inTransaction {
            createAdminTestTables()
            clearGradeTables()
        }
    }

    @Test
    fun `미리보기는 넣기 전의 아홉 가지 판정을 요청 순서대로 주고 응답은 계약의 이름과 칸 그대로다`() {
        val mixed = mixedRows()

        val response = data(preview(mixed.rows))

        assertThat(response.names()).containsExactlyInAnyOrder("readyCount", "createdCount", "results")
        assertThat(listOf("readyCount", "createdCount").map { response.path(it).asInt(-1) }).containsExactly(1, 0)
        val results = response.path("results").nodes()
        assertThat(results.map { it.text("outcome") }).containsExactly(
            "NOT_FOUND",
            "READY",
            "INVALID",
            "NAME_DIFFERENT",
            "DUPLICATED",
            "ALREADY_SOLD",
            "AMBIGUOUS",
            "ENDED",
            "NOT_REGISTERED",
        )
        assertMixedFields(results, mixed)
    }

    @Test
    fun `넣기는 넣을 수 있는 줄만 CREATED로 넣고 나머지 줄은 미리보기와 같은 판정을 요청 순서대로 준다`() {
        val mixed = mixedRows()

        val response = data(import(mixed.rows))

        assertThat(response.names()).containsExactlyInAnyOrder("readyCount", "createdCount", "results")
        assertThat(listOf("readyCount", "createdCount").map { response.path(it).asInt(-1) }).containsExactly(0, 1)
        val results = response.path("results").nodes()
        assertThat(results.map { it.text("outcome") }).containsExactly(
            "NOT_FOUND",
            "CREATED",
            "INVALID",
            "NAME_DIFFERENT",
            "DUPLICATED",
            "ALREADY_SOLD",
            "AMBIGUOUS",
            "ENDED",
            "NOT_REGISTERED",
        )
        assertMixedFields(results, mixed)
        assertThat(contracts(mixed.ready.pk)).hasSize(1)
        assertThat(contracts(mixed.sold.pk).map { it.text("contractName") }).containsExactly("테스트 계약")
        assertThat(listOf(mixed.renamed, mixed.ended).map { contracts(it.pk).size }).containsExactly(0, 0)
    }

    @Test
    fun `이름이 다른 줄은 confirmed를 켜고 다시 보내야 들어간다`() {
        val renamed = register(newTestStop("$token-이름 다름"))
        gradeTable(renamed.stop)
        val differentName = "${renamed.stop.name} 다름"

        val plain = saleRow(renamed.stop, name = differentName)
        val unconfirmed = saleRow(renamed.stop, name = differentName, confirmed = false)
        val confirmed = saleRow(renamed.stop, name = differentName, confirmed = true)

        assertThat(listOf(preview(listOf(plain)), import(listOf(plain)), import(listOf(unconfirmed))).map { outcomes(it) })
            .containsOnly(listOf("NAME_DIFFERENT"))
        assertThat(contracts(renamed.pk)).isEmpty()
        assertThat(outcomes(preview(listOf(confirmed)))).containsExactly("READY")
        assertThat(outcomes(import(listOf(confirmed)))).containsExactly("CREATED")
        assertThat(contracts(renamed.pk)).hasSize(1)
    }

    @Test
    fun `같은 코드를 쓰는 두 곳은 이름으로 가려져 각자의 정류장에 들어가고 서로 겹친 줄로 보지 않는다`() {
        val first = register(newTestStop("$token-같은 코드 가"))
        val second = register(newTestStop("$token-같은 코드 나").copy(arsNo = first.stop.arsNo))
        gradeTable(first.stop, second.stop)

        val results = data(import(listOf(saleRow(second.stop), saleRow(first.stop)))).path("results").nodes()

        assertThat(results.map { it.text("outcome") }).containsExactly("CREATED", "CREATED")
        assertThat(results.map { it.text("standardStopId") }).containsExactly(second.stop.stopId, first.stop.stopId)
        assertThat(results.map { it.text("matchedStopName") }).containsExactly(second.stop.name, first.stop.name)
        assertThat(listOf(first, second).map { contracts(it.pk).size }).containsExactly(1, 1)
    }

    @Test
    fun `같은 코드의 두 곳 중 등록되지 않은 곳의 줄은 confirmed를 켜도 NOT_REGISTERED이고 등록된 곳에 붙지 않는다`() {
        val registered = register(newTestStop("$token-같은 코드 등록"))
        val missing = newTestStop("$token-같은 코드 미등록").copy(arsNo = registered.stop.arsNo)
        gradeTable(registered.stop, missing)

        assertThat(outcomes(preview(listOf(saleRow(missing))))).containsExactly("NOT_REGISTERED")
        assertThat(outcomes(import(listOf(saleRow(missing))))).containsExactly("NOT_REGISTERED")
        assertThat(outcomes(import(listOf(saleRow(missing, confirmed = true))))).containsExactly("NOT_REGISTERED")
        assertThat(contracts(registered.pk)).isEmpty()
        assertThat(outcomes(import(listOf(saleRow(registered.stop))))).containsExactly("CREATED")
    }

    @Test
    fun `코드가 같은 곳이 둘 이상이고 이름으로도 하나로 정해지지 않으면 confirmed를 켜도 AMBIGUOUS이고 넣지 않는다`() {
        val first = register(newTestStop("$token-같은 코드 가"))
        val second = register(newTestStop("$token-같은 코드 나").copy(arsNo = first.stop.arsNo))
        val twin = register(newTestStop("$token-같은 이름"))
        val twinCopy = register(newTestStop("$token-같은 이름").copy(arsNo = twin.stop.arsNo))
        gradeTable(first.stop, second.stop, twin.stop, twinCopy.stop)
        val unknownName = saleRow(first.stop, name = "$token-모르는 이름", confirmed = true)
        val sameName = saleRow(twin.stop, confirmed = true)

        assertThat(outcomes(preview(listOf(unknownName, sameName)))).containsExactly("AMBIGUOUS", "AMBIGUOUS")
        assertThat(outcomes(import(listOf(unknownName, sameName)))).containsExactly("AMBIGUOUS", "AMBIGUOUS")
        assertThat(listOf(first, second, twin, twinCopy).map { contracts(it.pk).size }).containsOnly(0)
    }

    @Test
    fun `4자리 코드는 앞에 0을 채워 찾고 날짜는 세 가지 형식을 받아 종료일 23시 59분 59초까지 넣는다`() {
        val zeroLed = register(newTestStop("$token-앞자리 0").let { it.copy(arsNo = "0" + checkNotNull(it.arsNo).takeLast(4)) })
        val dotted = register(newTestStop("$token-점 날짜"))
        val short = register(newTestStop("$token-짧은 날짜"))
        gradeTable(zeroLed.stop, dotted.stop, short.stop)
        val dates = listOf(today.plusDays(40), today.plusDays(41), today.plusDays(42))
        val rows = listOf(
            saleRow(zeroLed.stop, endDate = iso(dates[0])) + ("arsNo" to checkNotNull(zeroLed.stop.arsNo).drop(1)),
            saleRow(dotted.stop, endDate = "%04d.%02d.%02d".format(dates[1].year, dates[1].monthValue, dates[1].dayOfMonth)),
            saleRow(short.stop, endDate = "%02d.%02d.%02d".format(dates[2].year % 100, dates[2].monthValue, dates[2].dayOfMonth)),
        )

        val previewed = data(preview(rows)).path("results").nodes()
        val imported = data(import(rows)).path("results").nodes()

        assertThat(previewed.map { it.text("outcome") }).containsExactly("READY", "READY", "READY")
        assertThat(previewed.map { it.text("standardStopId") }).containsExactly(zeroLed.stop.stopId, dotted.stop.stopId, short.stop.stopId)
        assertThat(imported.map { it.text("outcome") }).containsExactly("CREATED", "CREATED", "CREATED")
        val ends = listOf(zeroLed, dotted, short).map { OffsetDateTime.parse(contracts(it.pk).single().text("contractEndDate")).toInstant() }
        assertThat(ends).containsExactlyElementsOf(dates.map { endOf(it).toInstant() })
    }

    @Test
    fun `코드와 날짜의 형식이 다르거나 비어 있으면 INVALID이고 넣지 않는다`() {
        val stops = (1..5).map { register(newTestStop("$token-형식 $it")) }
        gradeTable(*stops.map { it.stop }.toTypedArray())
        val rows = listOf(
            saleRow(stops[0].stop) + ("arsNo" to "A1"),
            saleRow(stops[0].stop) + ("arsNo" to "123456"),
            saleRow(stops[1].stop, endDate = "%04d/%02d/%02d".format(endDate.year, endDate.monthValue, endDate.dayOfMonth)),
            saleRow(stops[2].stop, endDate = "%04d%02d%02d".format(endDate.year, endDate.monthValue, endDate.dayOfMonth)),
            saleRow(stops[3].stop, endDate = "${today.year + 1}-02-30"),
            saleRow(stops[4].stop) + ("endDate" to null),
            saleRow(stops[0].stop) + ("arsNo" to null),
        )

        val previewed = outcomes(preview(rows))
        val imported = outcomes(import(rows))

        assertThat(previewed).hasSize(rows.size).containsOnly("INVALID")
        assertThat(imported).hasSize(rows.size).containsOnly("INVALID")
        assertThat(stops.map { contracts(it.pk).size }).containsOnly(0)
    }

    @Test
    fun `종료일이 어제인 줄은 ENDED이고 오늘인 줄은 넣을 수 있다`() {
        val yesterday = register(newTestStop("$token-어제 종료"))
        val lastDay = register(newTestStop("$token-오늘 종료"))
        gradeTable(yesterday.stop, lastDay.stop)
        val rows = listOf(saleRow(yesterday.stop, endDate = iso(today.minusDays(1))), saleRow(lastDay.stop, endDate = iso(today)))

        assertThat(outcomes(preview(rows))).containsExactly("ENDED", "READY")
        assertThat(outcomes(import(rows))).containsExactly("ENDED", "CREATED")
        assertThat(listOf(yesterday, lastDay).map { contracts(it.pk).size }).containsExactly(0, 1)
    }

    @Test
    fun `같은 요청을 두 번 보내면 두 번째는 모두 ALREADY_SOLD이고 나눠 보낸 묶음에서 다시 나온 정류장도 걸러진다`() {
        val stops = (1..3).map { register(newTestStop("$token-판매 $it")) }
        val latter = register(newTestStop("$token-다음 묶음"))
        gradeTable(*(stops + latter).map { it.stop }.toTypedArray())
        val rows = stops.map { saleRow(it.stop) }

        val first = data(import(rows))
        val second = data(import(rows))
        val next = data(import(listOf(saleRow(stops[2].stop, endDate = iso(endDate.plusDays(5))), saleRow(latter.stop))))

        assertThat(first.path("results").nodes().map { it.text("outcome") }).containsOnly("CREATED").hasSize(3)
        assertThat(second.path("results").nodes().map { it.text("outcome") }).containsOnly("ALREADY_SOLD").hasSize(3)
        assertThat(second.path("createdCount").asInt(-1)).isZero()
        assertThat(next.path("results").nodes().map { it.text("outcome") }).containsExactly("ALREADY_SOLD", "CREATED")
        assertThat(listOf(second, next).map { response -> response.path("results").nodes().map { it.path("index").asInt(-1) } })
            .containsExactly(listOf(0, 1, 2), listOf(0, 1))
        assertThat((stops + latter).map { contracts(it.pk).size }).containsOnly(1)
    }

    @Test
    fun `1000줄 묶음 둘에 같은 줄이 겹쳐도 계약은 하나이고 뒤 묶음의 그 줄은 ALREADY_SOLD이며 index는 묶음마다 0부터다`() {
        val stops = (1..12).map { register(newTestStop("$token-묶음 $it")) }
        gradeTable(*stops.map { it.stop }.toTypedArray())
        val filler = List(995) { mapOf("arsNo" to "A1", "stopName" to "$token-형식 오류", "endDate" to iso(endDate)) }
        val former = filler.take(990) + stops.take(10).map { saleRow(it.stop) }
        val latter = stops.drop(7).map { saleRow(it.stop) } + filler

        val first = data(import(former)).path("results").nodes()
        val second = data(import(latter)).path("results").nodes()

        assertThat(listOf(first, second).map { results -> results.map { it.path("index").asInt(-1) } })
            .containsOnly((0 until 1000).toList())
        assertThat(first.drop(990).map { it.text("outcome") }).hasSize(10).containsOnly("CREATED")
        assertThat(second.take(5).map { it.text("outcome") })
            .containsExactly("ALREADY_SOLD", "ALREADY_SOLD", "ALREADY_SOLD", "CREATED", "CREATED")
        assertThat(second.take(5).map { it.text("standardStopId") }).containsExactlyElementsOf(stops.drop(7).map { it.stop.stopId })
        assertThat(stops.map { contracts(it.pk).size }).containsOnly(1)
    }

    @Test
    fun `예약이 잡힌 정류장도 들어가고 hasActiveBooking이 참이며 예약은 그대로다`() {
        val booked = register(newTestStop("$token-예약 있음"))
        val free = register(newTestStop("$token-예약 없음"))
        gradeTable(booked.stop, free.stop)
        val reservationId = insertReservation(booked.pk)
        val rows = listOf(saleRow(booked.stop), saleRow(free.stop))

        val previewed = data(preview(rows)).path("results").nodes()
        val imported = data(import(rows)).path("results").nodes()

        assertThat(previewed.map { it.text("outcome") to it.path("hasActiveBooking").asBoolean() })
            .containsExactly("READY" to true, "READY" to false)
        assertThat(imported.map { it.text("outcome") to it.path("hasActiveBooking").asBoolean() })
            .containsExactly("CREATED" to true, "CREATED" to false)
        assertThat(contracts(booked.pk)).hasSize(1)
        assertThat(reservationStatus(reservationId)).isEqualTo(ReservationStatus.PENDING)
    }

    @Test
    fun `일반 관리자와 관리 권한이 없는 관리자는 미리보기와 넣기가 403이고 아무것도 넣지 않는다`() {
        val stop = register(newTestStop("$token-권한"))
        gradeTable(stop.stop)
        val rows = listOf(saleRow(stop.stop))
        val denied = listOf(
            logIn(MemberType.ADMIN_USER),
            logIn(MemberType.ADMIN_DEVELOPER, setOf(Permission.READ, Permission.WRITE)),
        )

        val statuses = denied.flatMap { login -> listOf(PREVIEW, IMPORT).map { call("POST", it, mapOf("rows" to rows), login).statusCode() } }

        assertThat(statuses).hasSize(4).containsOnly(403)
        assertThat(contracts(stop.pk)).isEmpty()
        assertThat(auditRows()).isEmpty()
        assertThat(outcomes(call("POST", PREVIEW, mapOf("rows" to rows), logIn(MemberType.ADMIN_DEVELOPER)))).containsExactly("READY")
    }

    @Test
    fun `넣기는 감사 로그에 건수만 남기고 정류장 코드와 이름과 날짜는 남기지 않는다`() {
        val stops = (1..2).map { register(newTestStop("$token-감사 $it")) }
        val unknown = newTestStop("$token-감사 없는 코드")
        gradeTable(*stops.map { it.stop }.toTypedArray())
        val rows = stops.map { saleRow(it.stop) } + saleRow(unknown)

        assertThat(data(import(rows)).path("createdCount").asInt(-1)).isEqualTo(2)

        val audit = auditRows().single()
        val leaves = audit.leafTexts()
        assertThat(leaves).isNotEmpty().allMatch { it.matches(Regex("\\d+")) }.contains("2")
        assertThat(audit.toString())
            .doesNotContain(token, iso(endDate))
            .doesNotContain((stops.map { it.stop } + unknown).flatMap { listOfNotNull(it.stopId, it.arsNo, it.name) })
        assertThat(audit.hasArray()).isFalse()
    }

    @Test
    fun `넣은 계약은 기존 계약 목록과 상세에 오류 없이 나오고 새 출처 칸은 나오지 않는다`() {
        val stop = register(newTestStop("$token-계약 목록"))
        gradeTable(stop.stop)
        data(import(listOf(saleRow(stop.stop))))

        val listed = contracts(stop.pk).single()
        val detail = data(call("GET", "/contract/${listed.text("id")}"))

        listOf(listed, detail).forEach { contract ->
            assertThat(contract.names()).doesNotContain("origin", "memberId", "managerId")
            assertThat(listOf("stopId", "status", "contractName", "paymentCycle", "paymentMethod", "paymentStatus").map { contract.text(it) })
                .containsExactly(stop.pk.toString(), "ACTIVE", "기존 판매분 — ${stop.stop.name}", "MONTHLY", "BANK_TRANSFER", "PAID")
            assertThat(BigDecimal(contract.text("totalAmount"))).isEqualByComparingTo(BigDecimal.ZERO)
            assertThat(OffsetDateTime.parse(contract.text("contractStartDate"))).isAtSameInstantAs(today.atStartOfDay(KST).toOffsetDateTime())
            assertThat(OffsetDateTime.parse(contract.text("contractEndDate"))).isAtSameInstantAs(endOf(endDate))
        }
        assertThat(data(call("GET", "/contract?size=100")).path("items").size()).isPositive()
    }

    @Test
    fun `빈 목록과 1000줄을 넘는 목록은 400 VALIDATION_FAIL이고 1000줄은 받는다`() {
        val invalid = mapOf("arsNo" to "A1", "stopName" to "$token-형식 오류", "endDate" to iso(endDate))
        val rowCountError = 400 to CommonResult.VALIDATION_FAIL.code

        listOf(PREVIEW, IMPORT).forEach { path ->
            assertThat(error(call("POST", path, mapOf("rows" to emptyList<Any>())))).isEqualTo(rowCountError)
            assertThat(error(call("POST", path, mapOf("rows" to List(1001) { invalid })))).isEqualTo(rowCountError)
            val accepted = data(call("POST", path, mapOf("rows" to List(1000) { invalid }))).path("results").nodes()
            assertThat(accepted.map { it.path("index").asInt(-1) }).containsExactlyElementsOf(0 until 1000)
        }
    }

    private data class Registered(
        val stop: TestStop,
        val pk: UUID,
    )

    private data class MixedRows(
        val rows: List<Map<String, Any?>>,
        val ready: Registered,
        val renamed: Registered,
        val sold: Registered,
        val ended: Registered,
    )

    /** 미리보기에서 NOT_FOUND, READY, INVALID, NAME_DIFFERENT, DUPLICATED, ALREADY_SOLD, AMBIGUOUS, ENDED, NOT_REGISTERED가 나오는 줄 */
    private fun mixedRows(): MixedRows {
        val ready = register(newTestStop("$token-판매 가능"))
        val renamed = register(newTestStop("$token-이름 다름"))
        val sold = register(newTestStop("$token-이미 판매")).also { insertContract(it.pk) }
        val ended = register(newTestStop("$token-종료"))
        val unregistered = newTestStop("$token-미등록")
        val shared = newTestStop("$token-같은 코드 가")
        val sharedTwin = newTestStop("$token-같은 코드 나").copy(arsNo = shared.arsNo)
        gradeTable(ready.stop, renamed.stop, sold.stop, ended.stop, unregistered, shared, sharedTwin)
        val rows = listOf(
            saleRow(newTestStop("$token-없는 코드")),
            saleRow(ready.stop),
            mapOf("arsNo" to "A1", "stopName" to "$token-형식 오류", "endDate" to iso(endDate)),
            saleRow(renamed.stop, name = "${renamed.stop.name} 다름"),
            saleRow(ready.stop, endDate = iso(endDate.plusDays(10))),
            saleRow(sold.stop),
            saleRow(shared, name = "$token-모르는 이름"),
            saleRow(ended.stop, endDate = iso(today.minusDays(1))),
            saleRow(unregistered),
        )

        return MixedRows(rows, ready, renamed, sold, ended)
    }

    private fun assertMixedFields(results: List<JsonNode>, mixed: MixedRows) {
        val required = listOf("index", "arsNo", "stopName", "endDate", "outcome", "hasActiveBooking")
        assertThat(results.map { it.path("index").asInt(-1) }).containsExactlyElementsOf(results.indices)
        assertThat(results).allMatch { it.names().containsAll(required) }
        assertThat(results.map { it.path("hasActiveBooking").asBoolean(true) }).containsOnly(false)
        assertThat(results[1].names()).containsExactlyInAnyOrderElementsOf(required + listOf("matchedStopName", "standardStopId"))
        assertThat(listOf("arsNo", "stopName", "endDate", "matchedStopName", "standardStopId").map { results[1].text(it) })
            .containsExactly(mixed.ready.stop.arsNo, mixed.ready.stop.name, iso(endDate), mixed.ready.stop.name, mixed.ready.stop.stopId)
        assertThat(listOf("stopName", "matchedStopName", "standardStopId").map { results[3].text(it) })
            .containsExactly("${mixed.renamed.stop.name} 다름", mixed.renamed.stop.name, mixed.renamed.stop.stopId)
        assertThat(results[5].text("standardStopId")).isEqualTo(mixed.sold.stop.stopId)
        listOf(0, 2, 6).forEach { assertThat(results[it].names()).doesNotContain("matchedStopName", "standardStopId") }
    }

    private fun register(stop: TestStop): Registered = inTransaction {
        val pk = stop.save()
        saveManagedStop(pk)
        Registered(stop, pk)
    }

    private fun gradeTable(vararg stops: TestStop) {
        inTransaction { saveGradeTable(GradeTableStatus.CURRENT, *stops.map { it to "A" }.toTypedArray()) }
    }

    private fun insertContract(stopPk: UUID) {
        inTransaction {
            ContractTable.insert {
                it[id] = UUID.randomUUID()
                it[stopId] = stopPk
                it[contractName] = "테스트 계약"
                it[status] = ContractStatus.ACTIVE
                it[contractStartDate] = today.minusDays(10).atStartOfDay(KST).toOffsetDateTime()
                it[contractEndDate] = today.plusDays(60).atStartOfDay(KST).toOffsetDateTime()
            }
        }
    }

    private fun insertReservation(stopPk: UUID): UUID = inTransaction {
        ReservationTable.insertAndGetId {
            it[memberId] = UUID.randomUUID()
            it[stopId] = stopPk
            it[status] = ReservationStatus.PENDING
            it[holdExpiresAt] = OffsetDateTime.now(KST).plusDays(7)
            it[consultationRequestedAt] = OffsetDateTime.now(KST)
            it[desiredContractStartDate] = today.plusDays(30)
        }.value
    }

    private fun reservationStatus(id: UUID): ReservationStatus =
        inTransaction { ReservationTable.selectAll().where { ReservationTable.id eq id }.single()[ReservationTable.status] }

    private fun saleRow(
        stop: TestStop,
        endDate: String = iso(this.endDate),
        name: String = stop.name,
        confirmed: Boolean? = null,
    ): Map<String, Any?> = mapOf("arsNo" to stop.arsNo, "stopName" to name, "endDate" to endDate) +
        listOfNotNull(confirmed?.let { "confirmed" to it })

    private fun iso(date: LocalDate): String = date.toString()

    private fun endOf(date: LocalDate): OffsetDateTime = date.atTime(23, 59, 59).atZone(KST).toOffsetDateTime()

    private fun contracts(stopPk: UUID): List<JsonNode> = data(call("GET", "/contract?stopId=$stopPk&size=100")).path("items").nodes()

    private fun auditRows(): List<JsonNode> = inTransaction {
        AuditLogTable.selectAll()
            .where { (AuditLogTable.actorId eq adminId.toString()) and (AuditLogTable.action eq AuditAction.EXISTING_SALE_IMPORT) }
            .orderBy(AuditLogTable.id)
            .map { jsonMapper.readTree(it[AuditLogTable.detail] ?: "{}") }
    }

    private fun preview(rows: List<Map<String, Any?>>): HttpResponse<String> = call("POST", PREVIEW, mapOf("rows" to rows))

    private fun import(rows: List<Map<String, Any?>>): HttpResponse<String> = call("POST", IMPORT, mapOf("rows" to rows))

    private fun outcomes(response: HttpResponse<String>): List<String> = data(response).path("results").nodes().map { it.text("outcome") }

    /** 성공 응답인지 확인하고 data를 돌려준다 */
    private fun data(response: HttpResponse<String>): JsonNode {
        assertThat(response.statusCode()).describedAs(response.body()).isBetween(200, 299)
        val body = jsonMapper.readTree(response.body())
        assertThat(body.text("code")).isEqualTo("00000")

        return body.path("data")
    }

    private fun error(response: HttpResponse<String>): Pair<Int, String> =
        response.statusCode() to jsonMapper.readTree(response.body()).text("code")

    private fun JsonNode.nodes(): List<JsonNode> = (0 until size()).map { get(it) }

    private fun JsonNode.text(name: String): String = path(name).asString()

    private fun JsonNode.names(): Set<String> = propertyNames().toSet()

    private fun JsonNode.childNodes(): List<JsonNode> = if (isArray) nodes() else names().map { get(it) }

    private fun JsonNode.leafTexts(): List<String> = if (isContainer) childNodes().flatMap { it.leafTexts() } else listOf(asString())

    private fun JsonNode.hasArray(): Boolean = isArray || childNodes().any { it.hasArray() }

    private fun logIn(type: MemberType, permissions: Set<Permission> = setOf(Permission.READ, Permission.WRITE, Permission.MANAGE)) =
        sessionRepository.logIn(MemberPrincipal(adminId, type, true, permissions, LoginSite.ADMIN))

    private fun call(
        method: String,
        path: String,
        body: Any? = null,
        login: Map<String, String> = master,
    ): HttpResponse<String> {
        val publisher =
            body?.let { HttpRequest.BodyPublishers.ofString(jsonMapper.writeValueAsString(it)) } ?: HttpRequest.BodyPublishers.noBody()
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port/api/v1/admin$path"))
            .header("Content-Type", "application/json")
            .method(method, publisher)
        login.forEach { (name, value) -> request.header(name, value) }

        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun <T : Any> inTransaction(block: () -> T): T = TransactionTemplate(transactionManager).execute { block() }

    private companion object {

        const val PREVIEW = "/contract/existing-sales/preview"
        const val IMPORT = "/contract/existing-sales"
        val KST: ZoneId = ZoneId.of("Asia/Seoul")
    }
}
