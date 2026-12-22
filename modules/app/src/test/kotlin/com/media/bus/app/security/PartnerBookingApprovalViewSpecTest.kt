package com.media.bus.app.security

import com.media.bus.app.support.BOOKED_OK
import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.support.StopSpec
import com.media.bus.app.support.TargetSpec
import com.media.bus.app.support.bookingBoard
import com.media.bus.app.support.bookingDetail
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
import com.media.bus.reservation.booking.dto.ApprovalResult
import com.media.bus.reservation.booking.dto.ApproveBookingsCommand
import com.media.bus.reservation.booking.service.PartnerBookingFacade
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
import java.net.http.HttpResponse
import java.util.*

/** 가부킹 완료 부킹의 승인 정보(기간·계약 대상 이름)와 파트너에게 보이면 안 되는 계약 대상·계약 정보를 실제 요청으로 확인한다 */
@BusAppContextTest
@Import(PartnerApiTestConfig::class)
@DisplayName("파트너 API의 승인 정보")
class PartnerBookingApprovalViewSpecTest {

    @Autowired
    private lateinit var api: PartnerApiFixture

    @Autowired
    private lateinit var bookings: PartnerBookingFacade

    private val token = newSearchToken()
    private val startDate = koreaToday().plusDays(30)
    private val contractEndDate = startDate.plusDays(89)

    @BeforeEach
    fun setUp() = api.prepareBookingTables()

    @Test
    fun `가부킹 완료 부킹에만 기간과 계약 대상 이름의 approval이 있고 반려와 가부킹 취소와 신청 상태에는 없다`() {
        val partner = api.readyPartner()
        val adminId = namedAdmin()
        val stops = api.inTransaction {
            saveStops(StopSpec("$token 완료"), StopSpec("$token 반려"), StopSpec("$token 가부킹 취소"), StopSpec("$token 신청"))
        }
        val ids = bookedIds(api.requestBookings(partner.headers, stops.map { it.pk }, startDate))
        val (approvedId, rejectedId, cancelledId, pendingId) = ids
        val targetId = api.inTransaction { insertContractTarget(TargetSpec(name = TARGET_NAME)) }
        val groupId = approve(adminId, listOf(approvedId, cancelledId), targetId)
        bookings.reject(adminId, rejectedId, REJECT_REASON)
        bookings.cancelApproval(adminId, cancelledId, CANCEL_REASON)

        val list = api.myBookings(partner.headers)

        api.assertSuccess(list)
        val byId = api.items(list).associateBy { it.uuid("bookingId") }
        assertThat(byId.keys).containsExactlyInAnyOrderElementsOf(ids)
        assertThat(ids.map { byId.getValue(it).path("status").asString() }).containsExactly("APPROVED", "REJECTED", "REJECTED", "PENDING")
        assertThat(byId.getValue(approvedId).names()).containsExactlyInAnyOrderElementsOf(BOOKING_NAMES + listOf("decisionReason", "approval"))
        assertThat(byId.getValue(rejectedId).names()).containsExactlyInAnyOrderElementsOf(BOOKING_NAMES + "decisionReason")
        assertThat(byId.getValue(cancelledId).names()).containsExactlyInAnyOrderElementsOf(BOOKING_NAMES + "decisionReason")
        assertThat(byId.getValue(pendingId).names()).containsExactlyInAnyOrderElementsOf(BOOKING_NAMES)
        assertThat(
            ids.map {
                byId.getValue(it).get("decisionReason")?.asString()
            },
        ).containsExactly(APPROVE_REASON, REJECT_REASON, CANCEL_REASON, null)
        val approval = byId.getValue(approvedId).path("approval")
        assertThat(approval.names()).containsExactlyInAnyOrder("groupId", "contractStartDate", "contractEndDate", "contractTargetName")
        assertThat(approval.uuid("groupId")).isEqualTo(groupId)
        assertThat(approval.path("contractStartDate").asString()).isEqualTo(startDate.toString())
        assertThat(approval.path("contractEndDate").asString()).isEqualTo(contractEndDate.toString())
        assertThat(approval.path("contractTargetName").asString()).isEqualTo(TARGET_NAME)

        ids.forEach { id ->
            val detail = api.bookingDetail(partner.headers, id)
            api.assertSuccess(detail)
            assertThat(api.data(detail).path("booking")).isEqualTo(byId.getValue(id))
        }
        val cancelledHistory = history(api.bookingDetail(partner.headers, cancelledId))
        assertThat(cancelledHistory.map { it.path("action").asString() to it.get("reason")?.asString() }).containsExactlyInAnyOrder(
            "REQUESTED" to null,
            "APPROVED" to APPROVE_REASON,
            "APPROVAL_CANCELLED" to CANCEL_REASON,
        )
    }

    @Test
    fun `승인과 반려와 가부킹 취소를 처리한 관리자의 ID와 이름은 파트너 응답에 없다`() {
        val partner = api.readyPartner()
        val adminId = namedAdmin()
        val stops = api.inTransaction { saveStops(StopSpec("$token 완료"), StopSpec("$token 반려"), StopSpec("$token 가부킹 취소")) }
        val (approvedId, rejectedId, cancelledId) = bookedIds(api.requestBookings(partner.headers, stops.map { it.pk }, startDate))
        approve(adminId, listOf(approvedId, cancelledId), api.inTransaction { insertContractTarget() })
        bookings.reject(adminId, rejectedId, REJECT_REASON)
        bookings.cancelApproval(adminId, cancelledId, CANCEL_REASON)

        val responses =
            listOf(approvedId, rejectedId, cancelledId).map { api.bookingDetail(partner.headers, it) } + api.myBookings(partner.headers)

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
    fun `어떤 파트너 응답에도 계약 대상의 ID와 사업자등록번호와 주소와 메모와 겹친 계약의 내용이 없다`() {
        val agencyId = api.saveAgency()
        val otherAgencyId = api.saveAgency()
        val partner = api.readyPartner(agencyId)
        val adminId = namedAdmin()
        val stops = api.inTransaction {
            saveStops(StopSpec("$token 우리 완료"), StopSpec("$token 다른 회사 완료"), StopSpec("$token 계약 있음"), StopSpec("$token 비어 있음"))
        }
        val ourTarget = TargetSpec(name = TARGET_NAME, businessNo = "9990012345", address = "테스트주소 1", memo = "테스트대상메모 1")
        val otherTarget = TargetSpec(businessNo = "9990054321", address = "테스트주소 2", memo = "테스트대상메모 2")
        val ourTargetId = api.inTransaction { insertContractTarget(ourTarget) }
        val mine = bookedIds(api.requestBookings(partner.headers, listOf(stops[0].pk), startDate)).single()
        val groupId = approve(adminId, listOf(mine), ourTargetId)
        val start = startDate.startInKorea()
        val (other, contractId) = api.inTransaction {
            insertPartnerBooking(otherAgencyId, stops[1], ReservationStatus.APPROVED, target = otherTarget, holdExpiresAt = null) to
                insertContract(stops[2], start.minusDays(10), start.plusDays(60), name = CONTRACT_NAME)
        }
        val otherApproval = checkNotNull(other.approval)

        val responses = listOf(
            api.partnerMe(partner.headers),
            api.searchStops(partner.headers, token, startDate),
            api.bookingBoard(partner.headers, token),
            api.requestBookings(partner.headers, listOf(stops[1].pk, stops[2].pk, stops[3].pk), startDate),
            api.myBookings(partner.headers),
            api.bookingDetail(partner.headers, mine),
        )

        responses.forEach(api::assertSuccess)
        assertThat(api.statesOf(responses[1])).containsEntry(stops[1].pk, "BOOKED").containsEntry(stops[2].pk, "BOOKED")
        assertThat(api.outcomes(responses[3]).map { it.second }).containsExactly(ALREADY_BOOKED, ALREADY_BOOKED, BOOKED_OK)
        assertThat(api.data(responses[5]).path("booking").path("approval").path("contractTargetName").asString()).isEqualTo(TARGET_NAME)
        assertThat(api.data(responses[5]).path("booking").path("approval").uuid("groupId")).isEqualTo(groupId)
        val hidden = listOfNotNull(
            ourTargetId.toString(),
            ourTarget.businessNo,
            ourTarget.address,
            ourTarget.memo,
            otherApproval.contractTargetId.toString(),
            otherApproval.groupId.toString(),
            otherTarget.name,
            otherTarget.businessNo,
            otherTarget.address,
            otherTarget.memo,
            contractId.toString(),
            CONTRACT_NAME,
        )
        responses.forEach { response ->
            assertThat(response.body()).describedAs(response.uri().path).doesNotContain(*hidden.toTypedArray())
            assertThat(namesIn(api.json(response.body()))).describedAs(response.uri().path).doesNotContainAnyElementsOf(HIDDEN_NAMES)
        }
    }

    /** 이름을 파트너와 다르게 바꾼 최고 관리자 */
    private fun namedAdmin(): UUID {
        val adminId = api.saveMember(MemberType.ADMIN_MASTER).id
        api.inTransaction { MemberTable.update({ MemberTable.id eq adminId }) { it[memberName] = ADMIN_NAME } }

        return adminId
    }

    /** 승인 그룹 ID */
    private fun approve(
        adminId: UUID,
        bookingIds: List<UUID>,
        targetId: UUID,
    ): UUID {
        val result = bookings.approve(adminId, ApproveBookingsCommand(bookingIds, startDate, contractEndDate, targetId, APPROVE_REASON))
        assertThat(result).isInstanceOf(ApprovalResult.Approved::class.java)

        return checkNotNull((result as ApprovalResult.Approved).groupId)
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
        val BOOKING_NAMES = listOf(
            "bookingId",
            "bookingGroupId",
            "stopId",
            "arsNo",
            "stopName",
            "status",
            "desiredStartDate",
            "requesterName",
            "createdAt",
        )
        val HISTORY_NAMES = listOf("action", "reason", "holdExpiresAt", "actorType", "createdAt")
        val HIDDEN_NAMES =
            listOf("contractTargetId", "businessNo", "address", "conflicts", "contractId", "contractorName", "actorId", "actorName")
    }
}
