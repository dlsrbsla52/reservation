package com.media.bus.app.security

import com.media.bus.app.support.BOOKED_OK
import com.media.bus.app.support.BookingStop
import com.media.bus.app.support.ConfirmSpec
import com.media.bus.app.support.ContactSpec
import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.support.StopSpec
import com.media.bus.app.support.TargetSpec
import com.media.bus.app.support.bookingBoard
import com.media.bus.app.support.bookingDetail
import com.media.bus.app.support.bookingRow
import com.media.bus.app.support.checkStop
import com.media.bus.app.support.insertContract
import com.media.bus.app.support.insertContractTarget
import com.media.bus.app.support.insertPartnerBooking
import com.media.bus.app.support.items
import com.media.bus.app.support.koreaToday
import com.media.bus.app.support.myBookings
import com.media.bus.app.support.names
import com.media.bus.app.support.newSearchToken
import com.media.bus.app.support.outcomes
import com.media.bus.app.support.partnerMe
import com.media.bus.app.support.prepareBookingTables
import com.media.bus.app.support.requestBookings
import com.media.bus.app.support.saveStops
import com.media.bus.app.support.searchStops
import com.media.bus.app.support.startInKorea
import com.media.bus.app.support.statesOf
import com.media.bus.app.support.uuid
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.iam.member.entity.MemberTable
import com.media.bus.reservation.booking.dto.ConfirmBookingsCommand
import com.media.bus.reservation.booking.dto.ConfirmItemCommand
import com.media.bus.reservation.booking.dto.ConfirmNotes
import com.media.bus.reservation.booking.dto.ConfirmResult
import com.media.bus.reservation.booking.dto.ConfirmTerms
import com.media.bus.reservation.booking.entity.enums.UnitPriceSource
import com.media.bus.reservation.booking.service.PartnerBookingFacade
import com.media.bus.reservation.contract.pricing.PaymentPlan
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import tools.jackson.databind.JsonNode
import java.math.BigDecimal
import java.net.http.HttpResponse
import java.util.*

/** 확정된 부킹의 확정 정보(기간·계약 대상 이름)와 파트너에게 보이면 안 되는 확정·계약 대상·계약 정보를 실제 요청으로 확인한다 */
@BusAppContextTest
@Import(PartnerApiTestConfig::class)
@DisplayName("파트너 API의 확정 정보")
class PartnerBookingConfirmationViewSpecTest {

    @Autowired
    private lateinit var api: PartnerApiFixture

    @Autowired
    private lateinit var bookings: PartnerBookingFacade

    private val token = newSearchToken()
    private val today = koreaToday()
    private val startDate = today.plusDays(30)
    private val contractStartDate = today.minusDays(1)
    private val contractEndDate = today.plusDays(88)

    @BeforeEach
    fun setUp() = api.prepareBookingTables()

    @Test
    fun `확정된 부킹에만 기간과 계약 대상 이름의 confirmation이 있고 가부킹 완료와 반려와 가부킹 취소와 신청과 되돌린 부킹에는 없다`() {
        val partner = api.readyPartner()
        val adminId = namedAdmin()
        val stops = api.inTransaction {
            saveStops(
                StopSpec("$token 확정"),
                StopSpec("$token 가부킹 완료"),
                StopSpec("$token 반려"),
                StopSpec("$token 가부킹 취소"),
                StopSpec("$token 신청"),
                StopSpec("$token 되돌림"),
            )
        }
        val ids = bookedIds(api.requestBookings(partner.headers, stops.map { it.pk }, startDate))
        val (confirmedId, approvedId, rejectedId, cancelledId, pendingId) = ids
        val revertedId = ids[5]
        listOf(confirmedId, approvedId, cancelledId, revertedId).forEach { bookings.approve(adminId, it, APPROVE_REASON) }
        bookings.reject(adminId, rejectedId, REJECT_REASON)
        bookings.cancelApproval(adminId, cancelledId, CANCEL_REASON)
        val targetId = api.inTransaction { insertContractTarget(TargetSpec(name = TARGET_NAME)) }
        val groupId = confirm(adminId, listOf(stops[0] to confirmedId, stops[5] to revertedId), targetId)
        bookings.revertConfirm(adminId, revertedId, REVERT_REASON)

        val list = api.myBookings(partner.headers)

        api.assertSuccess(list)
        val byId = api.items(list).associateBy { it.uuid("bookingId") }
        assertThat(byId.keys).containsExactlyInAnyOrderElementsOf(ids)
        assertThat(ids.map { byId.getValue(it).path("status").asString() })
            .containsExactly("CONFIRMED", "APPROVED", "REJECTED", "REJECTED", "PENDING", "APPROVED")
        assertThat(
            byId.getValue(confirmedId).names(),
        ).containsExactlyInAnyOrderElementsOf(BOOKING_NAMES + listOf("decisionReason", "confirmation"))
        listOf(approvedId, rejectedId, cancelledId, revertedId).forEach {
            assertThat(
                byId.getValue(it).names(),
            ).describedAs(it.toString()).containsExactlyInAnyOrderElementsOf(BOOKING_NAMES + "decisionReason")
        }
        assertThat(byId.getValue(pendingId).names()).containsExactlyInAnyOrderElementsOf(BOOKING_NAMES)
        assertThat(ids.map { byId.getValue(it).get("decisionReason")?.asString() })
            .containsExactly(APPROVE_REASON, APPROVE_REASON, REJECT_REASON, CANCEL_REASON, null, REVERT_REASON)
        val confirmation = byId.getValue(confirmedId).path("confirmation")
        assertThat(confirmation.names()).containsExactlyInAnyOrder("contractStartDate", "contractEndDate", "contractTargetName")
        assertThat(confirmation.path("contractStartDate").asString()).isEqualTo(contractStartDate.toString())
        assertThat(confirmation.path("contractEndDate").asString()).isEqualTo(contractEndDate.toString())
        assertThat(confirmation.path("contractTargetName").asString()).isEqualTo(TARGET_NAME)
        assertThat(list.body()).doesNotContain(groupId.toString(), targetId.toString())
        assertThat(api.inTransaction { bookingRow(revertedId) }.confirmGroupId).isEqualTo(groupId)

        ids.forEach { id ->
            val detail = api.bookingDetail(partner.headers, id)
            api.assertSuccess(detail)
            assertThat(api.data(detail).path("booking")).isEqualTo(byId.getValue(id))
        }
        val revertedHistory = history(api.bookingDetail(partner.headers, revertedId))
        assertThat(revertedHistory.map { it.path("action").asString() to it.get("reason")?.asString() }).containsExactlyInAnyOrder(
            "REQUESTED" to null,
            "APPROVED" to APPROVE_REASON,
            "CONFIRMED" to null,
            "CONFIRM_REVERTED" to REVERT_REASON,
        )
    }

    @Test
    fun `승인과 확정과 되돌리기와 반려와 가부킹 취소를 처리한 관리자의 ID와 이름은 파트너 응답에 없다`() {
        val partner = api.readyPartner()
        val adminId = namedAdmin()
        val stops = api.inTransaction {
            saveStops(StopSpec("$token 확정"), StopSpec("$token 반려"), StopSpec("$token 가부킹 취소"), StopSpec("$token 되돌림"))
        }
        val (confirmedId, rejectedId, cancelledId, revertedId) = bookedIds(api.requestBookings(partner.headers, stops.map { it.pk }, startDate))
        listOf(confirmedId, cancelledId, revertedId).forEach { bookings.approve(adminId, it, APPROVE_REASON) }
        bookings.reject(adminId, rejectedId, REJECT_REASON)
        bookings.cancelApproval(adminId, cancelledId, CANCEL_REASON)
        confirm(adminId, listOf(stops[0] to confirmedId, stops[3] to revertedId), api.inTransaction { insertContractTarget() })
        bookings.revertConfirm(adminId, revertedId, REVERT_REASON)

        val responses =
            listOf(confirmedId, rejectedId, cancelledId, revertedId).map { api.bookingDetail(partner.headers, it) } +
                api.myBookings(partner.headers)

        responses.forEach { response ->
            api.assertSuccess(response)
            assertThat(response.body()).describedAs(response.uri().path).doesNotContain(adminId.toString(), ADMIN_NAME)
        }
        responses.dropLast(1).forEach { detail ->
            history(detail).forEach { assertThat(it.names()).isSubsetOf(HISTORY_NAMES) }
            assertThat(history(detail).filter { it.path("action").asString() != "REQUESTED" }.map { it.path("actorType").asString() })
                .isNotEmpty()
                .containsOnly("ADMIN")
        }
    }

    @Test
    fun `어떤 파트너 응답에도 확정의 그룹과 계약 대상의 ID와 번호와 주소와 메모와 단가와 등급과 납부 방식과 글자 칸과 겹친 계약의 내용이 없다`() {
        val agencyId = api.saveAgency()
        val otherAgencyId = api.saveAgency()
        val partner = api.readyPartner(agencyId)
        val stops = api.inTransaction {
            saveStops(
                StopSpec("$token 우리 확정", grade = "SSA"),
                StopSpec("$token 다른 회사 확정"),
                StopSpec("$token 계약 있음"),
                StopSpec("$token 비어 있음"),
            )
        }
        val ourSpec = ConfirmSpec(
            target = TargetSpec(name = TARGET_NAME, businessNo = "9990012345", address = "테스트주소 1", memo = "테스트대상메모 1"),
            bookingDate = today.minusDays(5),
            contractStartDate = contractStartDate,
            contractEndDate = contractEndDate,
            paymentType = PaymentPlan.LUMP_SUM,
            grade = "SSA",
            unitPrice = BigDecimal("6543210"),
            unitPriceSource = UnitPriceSource.MANUAL,
            regionName = "테스트지역이름",
            creativeNote = "테스트시안메모",
            reportNote = "테스트보고메모",
            replacementNote = "테스트교체메모",
            note = "테스트비고메모",
        )
        val otherSpec = ConfirmSpec(
            target = TargetSpec(businessNo = "9990054321", address = "테스트주소 2", memo = "테스트대상메모 2"),
            contractStartDate = today.plusDays(200),
            contractEndDate = today.plusDays(300),
            unitPrice = BigDecimal("5432109"),
        )
        val start = startDate.startInKorea()
        val (mine, other, contractId) = api.inTransaction {
            Triple(
                insertPartnerBooking(agencyId, stops[0], ReservationStatus.CONFIRMED, requesterId = partner.member.id, confirm = ourSpec),
                insertPartnerBooking(otherAgencyId, stops[1], ReservationStatus.CONFIRMED, contact = OTHER_CONTACT, confirm = otherSpec),
                insertContract(stops[2], start.minusDays(10), start.plusDays(60), name = CONTRACT_NAME),
            )
        }
        val ourConfirmation = checkNotNull(mine.confirmation)
        val otherConfirmation = checkNotNull(other.confirmation)

        val responses = listOf(
            api.partnerMe(partner.headers),
            api.searchStops(partner.headers, token, startDate),
            api.bookingBoard(partner.headers, token),
            api.requestBookings(partner.headers, listOf(stops[1].pk, stops[2].pk, stops[3].pk), startDate),
            api.myBookings(partner.headers),
            api.bookingDetail(partner.headers, mine.id),
            api.checkStop(partner.headers, stops[0].standardStopId, startDate),
        )

        responses.forEach(api::assertSuccess)
        assertThat(
            api.statesOf(responses[1]),
        ).containsEntry(stops[0].pk, "OURS").containsEntry(stops[1].pk, "BOOKED").containsEntry(stops[2].pk, "BOOKED")
        assertThat(api.outcomes(responses[3]).map { it.second }).containsExactly(ALREADY_BOOKED, ALREADY_BOOKED, BOOKED_OK)
        val shown = api.data(responses[5]).path("booking").path("confirmation")
        assertThat(shown.names()).containsExactlyInAnyOrder("contractStartDate", "contractEndDate", "contractTargetName")
        assertThat(shown.path("contractTargetName").asString()).isEqualTo(TARGET_NAME)
        assertThat(api.data(responses[6]).toList().single().path("ourBooking").path("status").asString()).isEqualTo("CONFIRMED")
        val hidden = listOfNotNull(
            ourConfirmation.groupId.toString(),
            ourConfirmation.contractTargetId.toString(),
            ourSpec.target.businessNo,
            ourSpec.target.address,
            ourSpec.target.memo,
            ourSpec.bookingDate.toString(),
            ourSpec.unitPrice.toPlainString(),
            ourSpec.regionName,
            ourSpec.creativeNote,
            ourSpec.reportNote,
            ourSpec.replacementNote,
            ourSpec.note,
            "\"SSA\"",
            "LUMP_SUM",
            otherConfirmation.groupId.toString(),
            otherConfirmation.contractTargetId.toString(),
            otherSpec.target.name,
            otherSpec.target.businessNo,
            otherSpec.target.address,
            otherSpec.target.memo,
            otherSpec.contractStartDate.toString(),
            otherSpec.unitPrice.toPlainString(),
            OTHER_CONTACT.contactName,
            OTHER_CONTACT.contactPhone,
            OTHER_CONTACT.contactEmail,
            contractId.toString(),
            CONTRACT_NAME,
        )
        val board = responses[2]
        val otherRow = api.items(board).single { it.uuid("stopId") == stops[1].pk }
        assertThat(otherRow.path("adEndDate").asString()).isEqualTo(otherSpec.contractEndDate.toString())
        responses.forEach { response ->
            assertThat(response.body()).describedAs(response.uri().path).doesNotContain(*hidden.toTypedArray())
            assertThat(namesIn(api.json(response.body()))).describedAs(response.uri().path).doesNotContainAnyElementsOf(HIDDEN_NAMES)
        }
        (responses - board).forEach { response ->
            assertThat(response.body()).describedAs(response.uri().path).doesNotContain(otherSpec.contractEndDate.toString())
            assertThat(namesIn(api.json(response.body()))).describedAs(response.uri().path).doesNotContain("regionName")
        }
    }

    /** 이름을 파트너와 다르게 바꾼 최고 관리자 */
    private fun namedAdmin(): UUID {
        val adminId = api.saveMember(MemberType.ADMIN_MASTER).id
        api.inTransaction { MemberTable.update({ MemberTable.id eq adminId }) { it[memberName] = ADMIN_NAME } }

        return adminId
    }

    /** 가부킹 완료된 부킹들을 한 그룹으로 확정하고 그룹 ID를 돌려준다 */
    private fun confirm(
        adminId: UUID,
        targets: List<Pair<BookingStop, UUID>>,
        targetId: UUID,
    ): UUID {
        val items = targets.map { (stop, bookingId) ->
            ConfirmItemCommand(
                bookingId,
                stop.standardStopId,
                stop.arsNo,
                stop.name,
                "A",
                BigDecimal("1000000"),
                UnitPriceSource.GRADE,
                null,
                ConfirmNotes(null, null, null, null),
            )
        }
        val command = ConfirmBookingsCommand(
            targets.map { it.second },
            ConfirmTerms(targetId, today, contractStartDate, contractEndDate, PaymentPlan.MONTHLY),
            items,
        )
        val result = bookings.confirm(adminId, command)
        assertThat(result).isInstanceOf(ConfirmResult.Confirmed::class.java)

        return checkNotNull((result as ConfirmResult.Confirmed).groupId)
    }

    /** 모든 정류장이 신청돼야 하는 요청의 부킹 ID들 */
    private fun bookedIds(response: HttpResponse<String>): List<UUID> {
        api.assertSuccess(response)
        val results = api.data(response).path("results").toList()
        assertThat(results.map { it.path("success").asBoolean() }).describedAs(response.body()).containsOnly(true)

        return results.map { it.uuid("bookingId") }
    }

    private fun history(detail: HttpResponse<String>): List<JsonNode> = api.data(detail).path("history").toList()

    /** JSON 안의 모든 칸 이름 */
    private fun namesIn(node: JsonNode): Set<String> = node.propertyNames().toSet() + node.toList().flatMap { namesIn(it) }

    private companion object {

        const val TARGET_NAME = "테스트병원"
        const val ADMIN_NAME = "처리관리자"
        const val CONTRACT_NAME = "테스트겹친계약"
        const val ALREADY_BOOKED = "R0016"
        const val APPROVE_REASON = "테스트 승인 사유"
        const val REJECT_REASON = "테스트 반려 사유"
        const val CANCEL_REASON = "테스트 가부킹 취소 사유"
        const val REVERT_REASON = "테스트 확정 되돌리기 사유"
        val OTHER_CONTACT = ContactSpec("다른회사담당", "031-555-6666", "other-contact@example.com")
        val BOOKING_NAMES = listOf(
            "bookingId",
            "bookingGroupId",
            "stopId",
            "arsNo",
            "stopName",
            "status",
            "desiredStartDate",
            "contractMonths",
            "advertiserName",
            "contactName",
            "contactPhone",
            "contactEmail",
            "requesterName",
            "createdAt",
        )
        val HISTORY_NAMES = listOf("action", "reason", "holdExpiresAt", "actorType", "createdAt")
        val HIDDEN_NAMES = listOf(
            "groupId",
            "confirmGroupId",
            "contractTargetId",
            "businessNo",
            "address",
            "conflicts",
            "contractId",
            "contractorName",
            "actorId",
            "actorName",
            "grade",
            "unitPrice",
            "unitPriceSource",
            "paymentType",
            "bookingDate",
            "creativeNote",
            "reportNote",
            "replacementNote",
            "note",
        )
    }
}
