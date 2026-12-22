package com.media.bus.app.security

import com.media.bus.app.support.KST
import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.support.PartnerBookingAdminFixture
import com.media.bus.app.support.PartnerBookingAdminFixture.Companion.HOME_REGION
import com.media.bus.app.support.TestAgency
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.AuditTargetType
import com.media.bus.reservation.booking.entity.enums.BookingAction
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Import
import tools.jackson.databind.JsonNode
import java.time.Duration
import java.time.OffsetDateTime
import java.time.temporal.ChronoUnit
import java.util.*

/** 부킹 설정(기본 유지 기간), 만료 없음, 기한 변경을 실제 요청과 DB(H2)로 확인한다 */
@BusAppContextTest
@Import(PartnerApiTestConfig::class)
@DisplayName("부킹 관리 만료")
class AdminPartnerBookingHoldSpecTest {

    @Autowired
    private lateinit var api: PartnerApiFixture

    @Autowired
    private lateinit var context: ApplicationContext

    private val fx by lazy { PartnerBookingAdminFixture(api, context) }
    private val master by lazy { api.admin() }

    @BeforeEach
    fun setUp() = fx.prepare()

    @Test
    fun `설정이 비어 있으면 신청과 승인 뒤에도 만료가 없고 만료 정리가 돌아도 그대로이며 다른 회사가 신청하면 R0016이다`() {
        val agency = homeAgency()
        val rival = fx.agency()
        val (pendingStop, approvedStop) = List(2) { fx.stop() }
        val (pending, approved) = fx.book(agency.id, fx.partner(agency.id).id, pendingStop, approvedStop)
        val settingBefore = api.data(fx.setting(master.headers))

        val approvedCodes = fx.codes(fx.approve(master.headers, listOf(approved)))
        fx.reservations.expireOverdueHolds()
        val rivalCommand = fx.command(rival.id, fx.partner(rival.id).id, listOf(pendingStop, approvedStop))
        val rivalCodes = fx.bookings.create(rivalCommand).items.map { it.errorCode }

        assertThat(approvedCodes).containsExactly(approved.toString() to null)
        assertThat(settingBefore.propertyNames()).containsExactly("noExpiry")
        assertThat(settingBefore.path("noExpiry").asBoolean()).isTrue()
        assertThat(listOf(pending, approved).map(fx::snapshot).map { it.status to it.holdExpiresAt })
            .containsExactly(ReservationStatus.PENDING to null, ReservationStatus.APPROVED to null)
        val items = fx.items(fx.list(master.headers, "?agencyId=${agency.id}"))
        assertThat(items.map { it.has("holdExpiresAt") }).containsOnly(false).hasSize(2)
        assertThat(rivalCodes).containsExactly("R0016", "R0016")
    }

    @Test
    fun `설정이 N일이면 신청과 승인 때부터 N일이고 설정을 바꿔도 이미 있는 부킹은 그대로다`() {
        val agency = homeAgency()
        val requester = fx.partner(agency.id).id
        val stops = List(2) { fx.stop() }

        api.assertSuccess(fx.putSetting(master.headers, 10))
        val booked = window { fx.book(agency.id, requester, *stops.toTypedArray()) }
        val (kept, approved) = booked.value
        val keptAt = fx.snapshot(kept).holdExpiresAt
        api.assertSuccess(fx.putSetting(master.headers, 20))
        val approval = window { fx.codes(fx.approve(master.headers, listOf(approved))) }

        assertThat(approval.value).containsExactly(approved.toString() to null)
        assertThat(listOf(kept, approved).map { fx.snapshot(it).holdExpiresAt }).allMatch { it != null }
        assertThat(keptAt?.toInstant()).isBetween(booked.from.plusDays(10).toInstant(), booked.to.plusDays(10).toInstant())
        assertThat(fx.snapshot(kept).holdExpiresAt).isEqualTo(keptAt)
        assertThat(fx.snapshot(approved).holdExpiresAt?.toInstant())
            .isBetween(approval.from.plusDays(20).toInstant(), approval.to.plusDays(20).toInstant())
    }

    @Test
    fun `확정된 부킹은 설정이 N일이어도 만료가 없고 만료 정리가 돌아도 그대로이며 한도에 들고 다른 회사가 신청하면 R0016이다`() {
        fx.holdDays(10)
        val agency = homeAgency()
        val rival = fx.agency()
        val stops = List(2) { fx.stop() }
        val ids = fx.book(agency.id, fx.partner(agency.id).id, *stops.toTypedArray())
        val approvedCodes = fx.codes(fx.approve(master.headers, ids))
        val expiresBefore = ids.map { fx.snapshot(it).holdExpiresAt }

        val group = fx.confirmedGroup(fx.confirm(master.headers, ids))
        fx.reservations.expireOverdueHolds()
        val rivalCodes = fx.bookings.create(fx.command(rival.id, fx.partner(rival.id).id, stops)).items.map { it.errorCode }

        assertThat(approvedCodes.map { it.second }).containsOnlyNulls().hasSize(2)
        assertThat(expiresBefore).allMatch { it != null }
        assertThat(ids.map(fx::snapshot).map { Triple(it.status, it.holdExpiresAt, it.confirmGroupId) })
            .containsOnly(Triple(ReservationStatus.CONFIRMED, null, group))
        assertThat(fx.items(fx.list(master.headers, "?agencyId=${agency.id}")).map { it.has("holdExpiresAt") }).containsOnly(false).hasSize(2)
        assertThat(fx.bookings.findQuota(agency.id).used).isEqualTo(2L)
        assertThat(rivalCodes).containsExactly("R0016", "R0016")
    }

    @Test
    fun `설정은 만료 없음이나 1일부터 365일까지로 바꾸고 범위 밖이거나 둘 다 있거나 둘 다 없으면 400이다`() {
        val accepted = listOf(1, 365).map { days ->
            api.assertSuccess(fx.putSetting(master.headers, days))
            settingOf(api.data(fx.setting(master.headers)))
        }
        val rejected = listOf(
            fx.settingBody(false, 0),
            fx.settingBody(false, 366),
            fx.settingBody(false, -1),
            fx.settingBody(true, 10),
            fx.settingBody(false, null),
            fx.settingBody(null, null),
        ).map { fx.putSettingBody(master.headers, it) }
        val afterRejected = settingOf(api.data(fx.setting(master.headers)))
        val cleared = fx.putSetting(master.headers, null)

        assertThat(accepted).containsExactly(false to 1, false to 365)
        assertThat(rejected.map { it.statusCode() to api.code(it) }).containsOnly(400 to "00260").hasSize(6)
        assertThat(afterRejected).isEqualTo(false to 365)
        api.assertSuccess(cleared)
        assertThat(settingOf(api.data(cleared))).isEqualTo(true to null)
        assertThat(settingOf(api.data(fx.setting(master.headers))) to fx.holdDaysInDb()).isEqualTo((true to null) to null)
    }

    @Test
    fun `설정 변경은 앞뒤 일수가 감사 로그에 남는다`() {
        val admin = api.admin()

        api.assertSuccess(fx.putSetting(admin.headers, 14))
        api.assertSuccess(fx.putSetting(admin.headers, 30))

        val rows = fx.audits(admin.member.id)
        assertThat(rows.map { it.action to it.targetType }).containsOnly(
            AuditAction.PARTNER_BOOKING_SETTING_CHANGE to AuditTargetType.PARTNER_BOOKING_SETTING,
        ).hasSize(2)
        assertThat(fx.detailValues(rows[0].detail)).contains("14")
        assertThat(fx.detailValues(rows[1].detail)).contains("14", "30")
    }

    @Test
    fun `기한 변경은 가부킹 신청과 완료에서 앞당기기와 미루기와 없애기가 되고 상태는 그대로다`() {
        fx.holdDays(10)
        val agency = homeAgency()
        val ids = fx.book(agency.id, fx.partner(agency.id).id, *Array(6) { fx.stop() })
        val pending = ids.take(3)
        val approved = ids.drop(3)
        fx.approveDirectly(*approved.toTypedArray())
        val earlier = OffsetDateTime.now(KST).plusDays(2).truncatedTo(ChronoUnit.SECONDS)
        val later = OffsetDateTime.now(KST).plusDays(40).truncatedTo(ChronoUnit.SECONDS)
        val before = ids.map(fx::snapshot)

        val codes = listOf(
            fx.hold(master.headers, listOf(pending[0], approved[0]), earlier),
            fx.hold(master.headers, listOf(pending[1], approved[1]), later),
            fx.hold(master.headers, listOf(pending[2], approved[2]), null),
        ).flatMap(fx::codes)

        assertThat(codes.map { it.second }).containsOnly(null).hasSize(6)
        assertThat(ids.map { fx.snapshot(it).holdExpiresAt?.toInstant() }).containsExactly(
            earlier.toInstant(),
            later.toInstant(),
            null,
            earlier.toInstant(),
            later.toInstant(),
            null,
        )
        assertThat(ids.map(fx::statusOf)).containsExactlyElementsOf(before.map { it.status })
        assertThat(ids.map { fx.actionsOf(it).last() }).containsOnly(BookingAction.HOLD_CHANGED)
        val lastRows = ids.map { api.data(fx.detail(master.headers, it)).path("history").last() }
        assertThat(lastRows.map { fx.textOrNull(it, "fromStatus") to fx.textOrNull(it, "toStatus") })
            .containsExactly(*Array(3) { "PENDING" to "PENDING" }, *Array(3) { "APPROVED" to "APPROVED" })
    }

    @Test
    fun `기한 변경은 지난 시각이면 R0011이고 끝난 부킹은 R0006이며 회원 예약과 없는 부킹은 R0017이다`() {
        fx.holdDays(10)
        val agency = homeAgency()
        val requester = fx.partner(agency.id).id
        val (pending, rejected, cancelled, expired, future) = fx.book(agency.id, requester, *Array(5) { fx.stop() })
        fx.bookings.reject(UUID.randomUUID(), rejected, "반려 사유")
        fx.bookings.cancel(agency.id, requester, cancelled)
        fx.expire(expired)
        val member = fx.memberReservation()
        val unknown = UUID.randomUUID()
        val targets = listOf(pending, rejected, cancelled, expired, member)
        val before = targets.map(fx::snapshot)

        val past = fx.codes(fx.hold(master.headers, listOf(pending), OffsetDateTime.now(KST).minusMinutes(1)))
        val ended = fx.codes(fx.hold(master.headers, listOf(rejected, cancelled, expired, member, unknown), OffsetDateTime.now(KST).plusDays(3)))
        val soon = OffsetDateTime.now(KST).plusMinutes(1).truncatedTo(ChronoUnit.SECONDS)
        val accepted = fx.codes(fx.hold(master.headers, listOf(future), soon))

        assertThat(past).containsExactly(pending.toString() to "R0011")
        assertThat(ended).containsExactly(
            rejected.toString() to "R0006",
            cancelled.toString() to "R0006",
            expired.toString() to "R0006",
            member.toString() to "R0017",
            unknown.toString() to "R0017",
        )
        assertThat(targets.map(fx::snapshot)).isEqualTo(before)
        assertThat(accepted).containsExactly(future.toString() to null)
        assertThat(fx.snapshot(future).holdExpiresAt?.toInstant()).isEqualTo(soon.toInstant())
    }

    @Test
    fun `기한 변경 요청은 만료 없음과 만료 일시가 둘 다 있거나 둘 다 없으면 400이고 아무것도 바뀌지 않는다`() {
        fx.holdDays(10)
        val agency = homeAgency()
        val id = fx.book(agency.id, fx.partner(agency.id).id, fx.stop()).single()
        val until = OffsetDateTime.now(KST).plusDays(20).truncatedTo(ChronoUnit.SECONDS)
        val before = fx.snapshot(id)

        val rejected = listOf(
            fx.holdBody(listOf(id), true, until),
            fx.holdBody(listOf(id), false, null),
            fx.holdBody(listOf(id), null, null),
        ).map { fx.process(master.headers, "hold", it) }
        val unchanged = fx.snapshot(id)
        val accepted = fx.codes(fx.process(master.headers, "hold", fx.holdBody(listOf(id), false, until)))

        assertThat(rejected.map { it.statusCode() to api.code(it) }).containsOnly(400 to "00260").hasSize(3)
        assertThat(unchanged).isEqualTo(before)
        assertThat(accepted).containsExactly(id.toString() to null)
        assertThat(fx.snapshot(id).holdExpiresAt?.toInstant()).isEqualTo(until.toInstant())
    }

    /** 정류장 기본 지역이 판매 구역인 회사 */
    private fun homeAgency(): TestAgency = fx.agency().also { fx.zone("PARTNER", it.id, HOME_REGION) }

    private fun settingOf(node: JsonNode): Pair<Boolean, Int?> =
        node.path("noExpiry").asBoolean() to fx.textOrNull(node, "defaultHoldDays")?.toInt()

    /** 블록 앞뒤 시각(1초 여유)과 결과 */
    private fun <T> window(block: () -> T): Timed<T> {
        val from = OffsetDateTime.now(KST).minus(SLACK)
        val value = block()

        return Timed(from, OffsetDateTime.now(KST).plus(SLACK), value)
    }

    /** 앞뒤 시각과 결과 */
    private data class Timed<T>(
        val from: OffsetDateTime,
        val to: OffsetDateTime,
        val value: T,
    )

    companion object {

        private val SLACK: Duration = Duration.ofSeconds(1)
    }
}
