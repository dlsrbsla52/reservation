package com.media.bus.app.security

import com.media.bus.app.support.BOOKED_OK
import com.media.bus.app.support.BookingStop
import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.support.PartnerPortCreateHook
import com.media.bus.app.support.StopSpec
import com.media.bus.app.support.TestStop
import com.media.bus.app.support.bookingsOf
import com.media.bus.app.support.clearGradeTables
import com.media.bus.app.support.insertPartnerBooking
import com.media.bus.app.support.koreaToday
import com.media.bus.app.support.newSearchToken
import com.media.bus.app.support.outcomes
import com.media.bus.app.support.prepareBookingTables
import com.media.bus.app.support.requestBookings
import com.media.bus.app.support.saveGradeTable
import com.media.bus.app.support.saveManagedStop
import com.media.bus.app.support.saveStops
import com.media.bus.app.support.uuid
import com.media.bus.app.support.whileFull
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.common.configuration.BulkheadProperties
import com.media.bus.stop.grade.entity.enums.GradeTableStatus
import io.github.resilience4j.bulkhead.BulkheadRegistry
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import java.net.http.HttpResponse
import java.util.*

/** 파트너 부킹 신청 응답에 묶음 번호가 언제 있는지 정류장별 결과와 함께 실제 요청으로 확인한다 */
@BusAppContextTest
@Import(PartnerApiTestConfig::class, PartnerPortCreateHook::class)
@DisplayName("파트너 부킹 신청의 묶음 번호")
class PartnerBookingGroupIdSpecTest {

    @Autowired
    private lateinit var api: PartnerApiFixture

    @Autowired
    private lateinit var hook: PartnerPortCreateHook

    @Autowired
    private lateinit var bulkheadRegistry: BulkheadRegistry

    @Autowired
    private lateinit var bulkheadProperties: BulkheadProperties

    private val token = newSearchToken()
    private val startDate = koreaToday().plusDays(30)

    @BeforeEach
    fun setUp() = api.prepareBookingTables()

    @AfterEach
    fun releaseHook() {
        hook.around = null
    }

    @Test
    fun `모든 정류장이 없는 정류장이면 묶음 번호가 없다`() {
        val partner = api.readyPartner()
        val unknown = listOf(UUID.randomUUID(), UUID.randomUUID())

        val response = api.requestBookings(partner.headers, unknown, startDate)

        api.assertSuccess(response)
        assertThat(api.outcomes(response)).containsExactly(unknown[0] to NOT_FOUND, unknown[1] to NOT_FOUND)
        assertThat(hasGroupId(response)).isFalse()
    }

    @Test
    fun `없는 정류장과 부킹할 수 없는 정류장만 있으면 묶음 번호가 없다`() {
        val partner = api.readyPartner()
        val ungraded = api.inTransaction { saveStops(StopSpec("$token 등급 없음", grade = null)) }.single()
        val unknown = UUID.randomUUID()

        val response = api.requestBookings(partner.headers, listOf(unknown, ungraded.pk), startDate)

        api.assertSuccess(response)
        assertThat(api.outcomes(response)).containsExactly(unknown to NOT_FOUND, ungraded.pk to NOT_BOOKABLE)
        assertThat(hasGroupId(response)).isFalse()
    }

    @Test
    fun `없는 정류장과 부킹할 수 없는 정류장이 섞여도 하나가 성공하면 저장된 부킹의 묶음 번호가 있다`() {
        val agencyId = api.saveAgency()
        val partner = api.readyPartner(agencyId)
        val stops = api.inTransaction { saveStops(StopSpec("$token 등급 없음", grade = null), StopSpec("$token 비어 있음")) }
        val unknown = UUID.randomUUID()

        val response = api.requestBookings(partner.headers, listOf(unknown, stops[0].pk, stops[1].pk), startDate)

        api.assertSuccess(response)
        assertThat(api.outcomes(response)).containsExactly(unknown to NOT_FOUND, stops[0].pk to NOT_BOOKABLE, stops[1].pk to BOOKED_OK)
        assertSavedGroupId(agencyId, response)
    }

    @Test
    fun `성공이 없어도 이미 부킹된 정류장이 하나 있으면 묶음 번호가 있다`() {
        val otherAgencyId = api.saveAgency()
        val partner = api.readyPartner()
        val stops = api.inTransaction { saveStops(StopSpec("$token 등급 없음", grade = null), StopSpec("$token 다른 회사 부킹")) }
        api.inTransaction { insertPartnerBooking(otherAgencyId, stops[1]) }

        val response = api.requestBookings(partner.headers, stops.map { it.pk }, startDate)

        api.assertSuccess(response)
        assertThat(api.outcomes(response)).containsExactly(stops[0].pk to NOT_BOOKABLE, stops[1].pk to ALREADY_BOOKED)
        assertThat(hasGroupId(response)).isTrue()
    }

    @Test
    fun `동시 요청 한도를 넘어 실패한 신청에는 묶음 번호가 있다`() {
        val partner = api.readyPartner()
        val stops = api.inTransaction { saveStops(StopSpec("$token 비어 있음"), StopSpec("$token 등급 없음", grade = null)) }
        val database = bulkheadRegistry.bulkhead(bulkheadProperties.databaseName)
        hook.around = { create -> database.whileFull(create) }

        val responses = listOf(listOf(stops[0].pk), listOf(stops[1].pk)).map { api.requestBookings(partner.headers, it, startDate) }

        responses.forEach(api::assertSuccess)
        assertThat(responses.map { api.outcomes(it).single().second }).containsOnly(BULKHEAD_FULL)
        assertThat(responses.map(::hasGroupId)).containsExactly(true, true)
    }

    @Test
    fun `신청 도중 정류장이 부킹할 수 있게 바뀌어 성공하면 묶음 번호가 있다`() {
        val agencyId = api.saveAgency()
        val partner = api.readyPartner(agencyId)
        val stop = api.inTransaction { saveStops(StopSpec("$token 등급 없음", grade = null)) }.single()
        hook.around = { create ->
            api.inTransaction { giveGrade(stop) }
            create()
        }

        val response = api.requestBookings(partner.headers, listOf(stop.pk), startDate)

        api.assertSuccess(response)
        assertThat(api.outcomes(response)).containsExactly(stop.pk to BOOKED_OK)
        assertSavedGroupId(agencyId, response)
    }

    @Test
    fun `신청 도중 정류장이 부킹할 수 없게 바뀌어 모두 거절되면 묶음 번호가 없다`() {
        val agencyId = api.saveAgency()
        val partner = api.readyPartner(agencyId)
        val stop = api.inTransaction { saveStops(StopSpec("$token 등급 있음")) }.single()
        hook.around = { create ->
            api.inTransaction { clearGradeTables() }
            create()
        }

        val response = api.requestBookings(partner.headers, listOf(stop.pk), startDate)

        api.assertSuccess(response)
        assertThat(api.outcomes(response)).containsExactly(stop.pk to NOT_BOOKABLE)
        assertThat(hasGroupId(response)).isFalse()
        assertThat(api.inTransaction { bookingsOf(agencyId) }).isEmpty()
    }

    private fun giveGrade(stop: BookingStop) {
        clearGradeTables()
        saveManagedStop(stop.pk)
        saveGradeTable(GradeTableStatus.CURRENT, TestStop(stop.standardStopId, stop.arsNo, stop.name) to "A")
    }

    private fun hasGroupId(response: HttpResponse<String>): Boolean = api.data(response).hasNonNull("bookingGroupId")

    /** 응답의 묶음 번호가 회사에 저장된 부킹 하나의 묶음 번호와 같은지 확인한다 */
    private fun assertSavedGroupId(agencyId: UUID, response: HttpResponse<String>) {
        assertThat(hasGroupId(response)).describedAs(response.body()).isTrue()
        val saved = api.inTransaction { bookingsOf(agencyId) }.single()
        assertThat(api.data(response).uuid("bookingGroupId")).isEqualTo(saved.bookingGroupId)
    }

    private companion object {

        const val NOT_FOUND = "R0012"
        const val NOT_BOOKABLE = "R0015"
        const val ALREADY_BOOKED = "R0016"
        const val BULKHEAD_FULL = "00270"
    }
}
