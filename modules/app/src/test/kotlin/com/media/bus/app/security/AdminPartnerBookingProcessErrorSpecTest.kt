package com.media.bus.app.security

import com.media.bus.app.support.KST
import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.support.PartnerBookingAdminFixture
import com.media.bus.app.support.PartnerBookingAdminPortHook
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.iam.audit.AuditAction
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Import
import java.net.http.HttpResponse
import java.time.Instant
import java.time.OffsetDateTime
import java.time.temporal.ChronoUnit
import java.util.*

/** 승인·반려·가부킹 취소·확정 되돌리기·기한 변경에서 한 건이 업무 예외가 아닌 예외로 끝나도 나머지를 처리하고 200으로 돌려주는지 실제 요청과 DB(H2)로 확인한다. 예외는 포트를 감싼 PartnerBookingAdminPortHook이 낸다 */
@BusAppContextTest
@Import(PartnerApiTestConfig::class, PartnerBookingAdminPortHook::class)
@DisplayName("부킹 관리 건별 처리의 서버 오류")
class AdminPartnerBookingProcessErrorSpecTest {

    @Autowired
    private lateinit var api: PartnerApiFixture

    @Autowired
    private lateinit var context: ApplicationContext

    @Autowired
    private lateinit var hook: PartnerBookingAdminPortHook

    private val fx by lazy { PartnerBookingAdminFixture(api, context) }

    @BeforeEach
    fun setUp() {
        fx.prepare()
        hook.reset()
    }

    @AfterEach
    fun tearDown() = hook.reset()

    @ParameterizedTest
    @ValueSource(strings = ["approve", "reject", "cancel-approval", "confirm/revert", "hold"])
    fun `가운데 한 건에서 업무 예외가 아닌 예외가 나면 200이고 그 건만 00100이며 앞뒤 건은 저장되고 성공한 건만 감사 로그가 남는다`(action: String) {
        val admin = api.admin()
        val agency = fx.agency()
        val ids = fx.book(agency.id, fx.partner(agency.id).id, fx.stop(), fx.stop(), fx.stop())
        val (first, failing, last) = ids
        prepare(action, ids)
        val until = OffsetDateTime.now(KST).plusDays(20).truncatedTo(ChronoUnit.SECONDS)
        hook.failingBookingIds = setOf(failing)

        val response = send(action, admin.headers, ids, until)

        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(200)
        assertThat(fx.outcomes(response).map { Triple(it.bookingId, it.success, it.errorCode) }).containsExactly(
            Triple(first.toString(), true, null),
            Triple(failing.toString(), false, "00100"),
            Triple(last.toString(), true, null),
        )
        assertThat(api.data(response).let { it.path("successCount").asInt() to it.path("failureCount").asInt() }).isEqualTo(2 to 1)
        assertThat(listOf(first, last).map(::stateOf)).containsOnly(expectedState(action, until))
        assertThat(fx.audits(admin.member.id).map { it.action to it.targetId }).containsExactlyInAnyOrder(
            auditAction(action) to first.toString(),
            auditAction(action) to last.toString(),
        )
    }

    /** 동작이 받는 상태로 만든다. 승인과 반려는 신청 그대로, 가부킹 취소와 기한 변경은 가부킹 완료, 되돌리기는 확정이다 */
    private fun prepare(action: String, ids: List<UUID>) {
        when (action) {
            "approve", "reject" -> Unit
            "cancel-approval", "hold" -> fx.approveDirectly(*ids.toTypedArray())
            "confirm/revert" -> {
                fx.approveDirectly(*ids.toTypedArray())
                fx.confirmDirectly(*ids.toTypedArray())
            }

            else -> throw IllegalArgumentException(action)
        }
    }

    private fun send(
        action: String,
        headers: Map<String, String>,
        ids: List<UUID>,
        until: OffsetDateTime,
    ): HttpResponse<String> = when (action) {
        "approve" -> fx.approve(headers, ids)
        "reject" -> fx.reject(headers, ids, "반려 사유")
        "cancel-approval" -> fx.cancelApproval(headers, ids, "가부킹 취소 사유")
        "confirm/revert" -> fx.revert(headers, ids, "되돌리기 사유")
        "hold" -> fx.hold(headers, ids, until)
        else -> throw IllegalArgumentException(action)
    }

    /** 처리된 부킹의 상태와 만료 일시. 설정이 비어 있어 기한 변경 말고는 만료가 없다 */
    private fun expectedState(action: String, until: OffsetDateTime): Pair<ReservationStatus, Instant?> = when (action) {
        "approve", "confirm/revert" -> ReservationStatus.APPROVED to null
        "reject", "cancel-approval" -> ReservationStatus.REJECTED to null
        "hold" -> ReservationStatus.APPROVED to until.toInstant()
        else -> throw IllegalArgumentException(action)
    }

    private fun auditAction(action: String): String = when (action) {
        "approve" -> AuditAction.PARTNER_BOOKING_APPROVE
        "reject" -> AuditAction.PARTNER_BOOKING_REJECT
        "cancel-approval" -> AuditAction.PARTNER_BOOKING_CANCEL_APPROVAL
        "confirm/revert" -> AuditAction.PARTNER_BOOKING_CONFIRM_REVERT
        "hold" -> AuditAction.PARTNER_BOOKING_HOLD_CHANGE
        else -> throw IllegalArgumentException(action)
    }

    private fun stateOf(bookingId: UUID): Pair<ReservationStatus, Instant?> =
        fx.snapshot(bookingId).let { it.status to it.holdExpiresAt?.toInstant() }
}
