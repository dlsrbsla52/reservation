package com.media.bus.app.security

import com.media.bus.app.support.BookingStop
import com.media.bus.app.support.ConfirmSpec
import com.media.bus.app.support.ContactSpec
import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.support.StopSpec
import com.media.bus.app.support.TargetSpec
import com.media.bus.app.support.agencyName
import com.media.bus.app.support.bookingBoard
import com.media.bus.app.support.insertContract
import com.media.bus.app.support.insertMemberReservation
import com.media.bus.app.support.insertPartnerBooking
import com.media.bus.app.support.items
import com.media.bus.app.support.koreaToday
import com.media.bus.app.support.names
import com.media.bus.app.support.newSearchToken
import com.media.bus.app.support.prepareBookingTables
import com.media.bus.app.support.saveStops
import com.media.bus.app.support.startInKorea
import com.media.bus.app.support.uuid
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.reservation.contract.entity.enums.ContractStatus
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import tools.jackson.databind.JsonNode
import java.net.http.HttpResponse
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*

/** 부킹 현황판의 상태, 광고 종료일, 지역 이름, 계약 줄을 실제 요청으로 확인한다 */
@BusAppContextTest
@Import(PartnerApiTestConfig::class)
@DisplayName("파트너 부킹 현황판 응답")
class PartnerBookingBoardApiSpecTest {

    @Autowired
    private lateinit var api: PartnerApiFixture

    private val token = newSearchToken()
    private val today = koreaToday()
    private val adEndDate = today.plusDays(150)

    @BeforeEach
    fun setUp() = api.prepareBookingTables()

    @Test
    fun `부킹마다 상태가 나오고 우리와 다른 회사의 확정에만 광고 종료일이 있다`() {
        val agencyId = api.saveAgency()
        val otherAgencyId = api.saveAgency()
        val partner = api.readyPartner(agencyId)
        val stops = api.inTransaction {
            saveStops(
                StopSpec("$token 우리 신청"),
                StopSpec("$token 우리 확정"),
                StopSpec("$token 다른 회사 신청"),
                StopSpec("$token 다른 회사 완료"),
                StopSpec("$token 다른 회사 확정", hasArsNo = false),
                StopSpec("$token 회원 예약"),
            )
        }
        api.inTransaction {
            insertPartnerBooking(agencyId, stops[0])
            insertPartnerBooking(agencyId, stops[1], ReservationStatus.CONFIRMED, confirm = ConfirmSpec(contractEndDate = adEndDate))
            insertPartnerBooking(otherAgencyId, stops[2])
            insertPartnerBooking(otherAgencyId, stops[3], ReservationStatus.APPROVED)
            insertPartnerBooking(
                otherAgencyId,
                stops[4],
                ReservationStatus.CONFIRMED,
                confirm = ConfirmSpec(contractEndDate = adEndDate.plusDays(1)),
            )
            insertMemberReservation(stops[5])
        }

        val rows = rowsByStop(api.bookingBoard(partner.headers, token))

        assertThat(rows.keys).containsExactlyInAnyOrderElementsOf(stops.map { it.pk })
        assertRow(rows, stops[0], "PENDING", ours = true)
        assertRow(rows, stops[1], "CONFIRMED", ours = true, endDate = adEndDate)
        assertRow(rows, stops[2], "PENDING")
        assertRow(rows, stops[3], "APPROVED")
        assertRow(rows, stops[4], "CONFIRMED", endDate = adEndDate.plusDays(1))
        assertRow(rows, stops[5], "PENDING")
    }

    @Test
    fun `끝나지 않은 점유 계약만 어느 회사에게나 우리 것이 아닌 계약 줄로 나온다`() {
        val partners = List(2) { api.readyPartner() }
        val stops = api.inTransaction {
            saveStops(
                StopSpec("$token 진행"),
                StopSpec("$token 시작 전", hasArsNo = false),
                StopSpec("$token 만료"),
                StopSpec("$token 취소"),
                StopSpec("$token 종료 일시 지남"),
            )
        }
        val start = today.minusDays(10).startInKorea()
        val end = adEndDate.plusDays(1).startInKorea()
        api.inTransaction {
            insertContract(stops[0], start, end)
            insertContract(stops[1], today.plusDays(20).startInKorea(), end.minusSeconds(1), ContractStatus.PENDING)
            insertContract(stops[2], start, end, ContractStatus.EXPIRED)
            insertContract(stops[3], start, end, ContractStatus.CANCELLED)
            insertContract(stops[4], start, OffsetDateTime.now().minusMinutes(1))
        }

        partners.forEach { partner ->
            val response = api.bookingBoard(partner.headers, token)
            val rows = rowsByStop(response)

            assertThat(api.data(response).path("totalCnt").asLong()).isEqualTo(2L)
            assertThat(rows.keys).containsExactlyInAnyOrder(stops[0].pk, stops[1].pk)
            assertRow(rows, stops[0], "CONTRACTED", endDate = adEndDate)
            assertRow(rows, stops[1], "CONTRACTED", endDate = adEndDate)
        }
    }

    @Test
    fun `지역 이름은 관리 대상 정류장의 지역 전체 이름이고 계약 줄에도 나오며 지역이 없으면 칸이 빠진다`() {
        val partner = api.readyPartner()
        val otherAgencyId = api.saveAgency()
        val stops = api.inTransaction {
            saveStops(
                StopSpec("$token 부킹", region = "11110"),
                StopSpec("$token 계약", region = "41110"),
                StopSpec("$token 지역 없는 부킹"),
                StopSpec("$token 지역 없는 계약"),
                StopSpec("$token 관리 안 하는 부킹", managed = false),
                StopSpec("$token 관리 안 하는 계약", managed = false),
            )
        }
        api.inTransaction {
            listOf(stops[0], stops[2], stops[4]).forEach { insertPartnerBooking(otherAgencyId, it) }
            listOf(stops[1], stops[3], stops[5]).forEach {
                insertContract(it, today.startInKorea(), adEndDate.plusDays(1).startInKorea())
            }
        }

        val rows = rowsByStop(api.bookingBoard(partner.headers, token))

        assertThat(rows.keys).containsExactlyInAnyOrderElementsOf(stops.map { it.pk })
        assertRow(rows, stops[0], "PENDING", regionName = "서울특별시 종로구")
        assertRow(rows, stops[1], "CONTRACTED", endDate = adEndDate, regionName = "경기도 수원시")
        assertRow(rows, stops[2], "PENDING")
        assertRow(rows, stops[3], "CONTRACTED", endDate = adEndDate)
        assertRow(rows, stops[4], "PENDING")
        assertRow(rows, stops[5], "CONTRACTED", endDate = adEndDate)
    }

    @Test
    fun `다른 회사와 부킹과 계약의 내용은 현황판 응답에 없다`() {
        val partner = api.readyPartner()
        val otherAgencyId = api.saveAgency()
        val requesterId = UUID.randomUUID()
        val stops = api.inTransaction {
            saveStops(StopSpec("$token 신청", region = "11110"), StopSpec("$token 확정"), StopSpec("$token 계약"), StopSpec("$token 회원 예약"))
        }
        val desiredStartDate = today.plusDays(77)
        val holdExpiresAt = today.plusDays(88).startInKorea().plusHours(12)
        val spec = ConfirmSpec(
            target = TargetSpec(businessNo = "9990012345", address = "테스트주소", memo = "테스트대상메모"),
            bookingDate = today.minusDays(66),
            contractStartDate = today.plusDays(55),
            contractEndDate = adEndDate,
        )
        val contractStartDate = today.minusDays(44)
        val bookings = api.inTransaction {
            listOf(ReservationStatus.PENDING, ReservationStatus.CONFIRMED).mapIndexed { index, status ->
                insertPartnerBooking(
                    otherAgencyId,
                    stops[index],
                    status,
                    requesterId = requesterId,
                    desiredStartDate = desiredStartDate,
                    advertiserName = OTHER_ADVERTISER,
                    memo = OTHER_MEMO,
                    holdExpiresAt = holdExpiresAt,
                    contact = OTHER_CONTACT,
                    confirm = spec,
                )
            }
        }
        val contractId = api.inTransaction {
            insertContract(stops[2], contractStartDate.startInKorea(), adEndDate.plusDays(1).startInKorea(), name = CONTRACT_NAME)
        }
        val reservationId = api.inTransaction { insertMemberReservation(stops[3]) }

        val response = api.bookingBoard(partner.headers, token)

        val rows = rowsByStop(response)
        assertThat(rows.keys).containsExactlyInAnyOrderElementsOf(stops.map { it.pk })
        assertRow(rows, stops[0], "PENDING", regionName = "서울특별시 종로구")
        assertRow(rows, stops[1], "CONFIRMED", endDate = adEndDate)
        assertRow(rows, stops[2], "CONTRACTED", endDate = adEndDate)
        assertRow(rows, stops[3], "PENDING")
        val confirmation = checkNotNull(bookings[1].confirmation)
        val hidden = bookings.flatMap { listOf(it.id.toString(), it.bookingGroupId.toString()) } + listOfNotNull(
            otherAgencyId.toString(),
            api.agencyName(otherAgencyId),
            requesterId.toString(),
            contractId.toString(),
            reservationId.toString(),
            confirmation.groupId.toString(),
            confirmation.contractTargetId.toString(),
            confirmation.contractTargetName,
            spec.target.businessNo,
            spec.target.address,
            spec.target.memo,
            spec.bookingDate.toString(),
            spec.contractStartDate.toString(),
            desiredStartDate.toString(),
            holdExpiresAt.toLocalDate().toString(),
            contractStartDate.toString(),
            CONTRACT_NAME,
            OTHER_ADVERTISER,
            OTHER_MEMO,
            OTHER_CONTACT.contactName,
            OTHER_CONTACT.contactPhone,
            OTHER_CONTACT.contactEmail,
        )
        assertThat(response.body()).doesNotContain(*hidden.toTypedArray())
    }

    /** 정류장마다 한 줄인 현황판의 줄 */
    private fun rowsByStop(response: HttpResponse<String>): Map<UUID, JsonNode> {
        api.assertSuccess(response)
        val items = api.items(response)
        assertThat(items.map { it.uuid("stopId") }).doesNotHaveDuplicates()

        return items.associateBy { it.uuid("stopId") }
    }

    /** 한 줄의 값이 모두 맞고 다른 칸이 없는지 확인한다. null인 값은 칸이 빠져야 한다 */
    private fun assertRow(
        rows: Map<UUID, JsonNode>,
        stop: BookingStop,
        status: String,
        ours: Boolean = false,
        endDate: LocalDate? = null,
        regionName: String? = null,
    ) {
        val row = rows.getValue(stop.pk)
        val optional = mapOf("arsNo" to stop.arsNo, "adEndDate" to endDate?.toString(), "regionName" to regionName)
        val present = optional.filterValues { it != null }.keys
        assertThat(row.names()).describedAs(stop.name)
            .containsExactlyInAnyOrderElementsOf(listOf("stopId", "stopName", "ours", "status") + present)
        optional.forEach { (name, value) -> assertThat(row.get(name)?.asString()).describedAs("${stop.name} $name").isEqualTo(value) }
        assertThat(row.path("stopName").asString()).isEqualTo(stop.name)
        assertThat(row.path("status").asString()).describedAs(stop.name).isEqualTo(status)
        assertThat(row.path("ours").asBoolean()).describedAs(stop.name).isEqualTo(ours)
    }

    private companion object {

        const val CONTRACT_NAME = "테스트비밀계약"
        const val OTHER_ADVERTISER = "다른회사광고주"
        const val OTHER_MEMO = "다른회사메모"
        val OTHER_CONTACT = ContactSpec("다른회사담당", "031-555-6666", "other-contact@example.com")
    }
}
