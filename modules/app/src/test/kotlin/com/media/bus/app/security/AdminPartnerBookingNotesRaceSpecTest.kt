package com.media.bus.app.security

import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.support.PartnerBookingAdminFixture
import com.media.bus.app.support.PartnerBookingAdminPortHook
import com.media.bus.app.support.TestNotes
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Import
import java.net.http.HttpResponse
import java.util.*
import java.util.concurrent.atomic.AtomicReference

/** 글자 칸 수정이 reservation에서 끝난 직후 다른 관리자가 확정을 되돌려도 수정 응답이 500이 아닌지 실제 요청과 DB(H2)로 확인한다. 경쟁 순간은 포트를 감싼 PartnerBookingAdminPortHook이 만든다 */
@BusAppContextTest
@Import(PartnerApiTestConfig::class, PartnerBookingAdminPortHook::class)
@DisplayName("부킹 관리 글자 칸 수정과 되돌리기의 경쟁")
class AdminPartnerBookingNotesRaceSpecTest {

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

    @Test
    fun `글자 칸 수정 직후 다른 관리자가 확정을 되돌려도 200이고 방금 고친 글자 칸과 그 그룹의 기간과 대상을 돌려주며 고친 글자 칸이 저장된다`() {
        val admin = api.admin()
        val other = api.admin()
        val agency = fx.agency()
        val id = fx.book(agency.id, fx.partner(agency.id).id, fx.stop()).single()
        fx.approveDirectly(id)
        val marker = UUID.randomUUID().toString().take(8)
        val group = fx.confirmDirectly(id, notes = TestNotes("creative-old-$marker", "report-old-$marker", null, "note-old-$marker"))
        val changed = TestNotes("creative-new-$marker", "report-new-$marker", "replacement-new-$marker", "note-new-$marker")
        val reverted = AtomicReference<HttpResponse<String>?>(null)
        hook.afterNextNotesUpdate { reverted.set(fx.revert(other.headers, listOf(id), "다른 관리자가 되돌림")) }

        val response = fx.updateNotes(admin.headers, id, changed)

        val revert = reverted.get()
        assertThat(revert).describedAs("글자 칸 수정 직후의 되돌리기").isNotNull()
        assertThat(fx.codes(checkNotNull(revert))).containsExactly(id.toString() to null)
        assertThat(fx.statusOf(id)).isEqualTo(ReservationStatus.APPROVED)
        api.assertSuccess(response)
        val data = api.data(response)
        assertThat(listOf("creativeNote", "reportNote", "replacementNote", "note").map { fx.textOrNull(data, it) })
            .containsExactly(changed.creativeNote, changed.reportNote, changed.replacementNote, changed.note)
        assertThat(listOf("contractStartDate", "contractEndDate", "contractTargetId").map { fx.textOrNull(data, it) })
            .containsExactly(fx.periodStart().toString(), fx.periodEnd().toString(), fx.defaultTarget.id.toString())
        assertThat(fx.itemRow(group, id).notes).isEqualTo(changed)
    }
}
