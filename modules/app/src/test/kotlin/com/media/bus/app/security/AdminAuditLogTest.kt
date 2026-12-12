package com.media.bus.app.security

import com.media.bus.app.web.BusAppContextTest
import com.media.bus.app.web.logIn
import com.media.bus.app.web.seedTestRegions
import com.media.bus.app.web.siteHeader
import com.media.bus.content.dto.InquiryCreateRequest
import com.media.bus.content.entity.InquiryEntity
import com.media.bus.content.entity.InquiryTable
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.entity.member.Permission
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.iam.admin.entity.CommissionRateHistoryTable
import com.media.bus.iam.admin.entity.ManagerCommissionTable
import com.media.bus.iam.audit.entity.AuditLogTable
import com.media.bus.iam.audit.entity.enumerated.AuditResult
import com.media.bus.iam.auth.entity.*
import com.media.bus.iam.member.entity.MemberEntity
import com.media.bus.iam.member.entity.MemberTable
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import com.media.bus.iam.sales.entity.*
import com.media.bus.iam.sales.service.SalesCalendar
import com.media.bus.reservation.contract.entity.*
import com.media.bus.reservation.reservation.entity.ReservationConsultationTable
import com.media.bus.reservation.reservation.entity.ReservationEntity
import com.media.bus.reservation.reservation.entity.ReservationTable
import com.media.bus.stop.dto.request.SimpleStopCreateRequest
import com.media.bus.stop.entity.StopEntity
import com.media.bus.stop.entity.StopPriceTable
import com.media.bus.stop.entity.StopTable
import com.media.bus.stop.entity.enums.StopType
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.session.FindByIndexNameSessionRepository
import org.springframework.session.MapSession
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.*

/** 누가 무엇을 했는지 감사 로그에 남고, 개인정보 원문은 남지 않는지 실제 요청과 DB로 확인한다 */
@BusAppContextTest
@DisplayName("감사 로그")
class AdminAuditLogTest {

    @Autowired
    private lateinit var sessionRepository: FindByIndexNameSessionRepository<MapSession>

    @Autowired
    private lateinit var passwordEncoder: PasswordEncoder

    @Autowired
    private lateinit var transactionManager: PlatformTransactionManager

    @Autowired
    private lateinit var jsonMapper: JsonMapper

    @Value("\${local.server.port}")
    private var port: Int = 0

    private val http = HttpClient.newHttpClient()

    private val adminId = UUID.randomUUID()
    private val loginId = "user_${UUID.randomUUID().toString().take(8)}"
    private lateinit var memberId: UUID

    @BeforeEach
    fun setUp() {
        memberId = inTransaction {
            listOf("auth", "audit", "reservation", "stop", "content")
                .forEach { TransactionManager.current().exec("CREATE SCHEMA IF NOT EXISTS $it") }
            SchemaUtils.create(
                MemberTable, RoleTable, PermissionTable, MemberRoleTable, RolePermissionTable, ManagerCommissionTable,
                CommissionRateHistoryTable, AuditLogTable, ReservationTable, ReservationConsultationTable, ContractTable,
                ContractDetailTable, StopTable, StopPriceTable, InquiryTable, ContractPricingPolicyTable,
                ContractPricingPlanRuleTable, ContractPricingDiscountTierTable, SalesAgencyTable, SellerTypePeriodTable,
                CommissionRateTableTable, CommissionPremiumDistrictVersionTable, CommissionPremiumDistrictTable, SalesAgencyRateTable,
            )
            seedTestRegions()
            val member = MemberEntity.create(
                loginId,
                checkNotNull(passwordEncoder.encode(PASSWORD)),
                "$loginId@example.com",
                "01012345678",
                null,
                "홍길동",
            )
            MemberRoleEntity.create(member, role(MemberType.MEMBER))
            role(MemberType.ADMIN_USER)
            member.id.value
        }
    }

    @Nested
    @DisplayName("로그인 실패")
    inner class LoginFailure {

        private fun logIn(id: String = loginId, password: String = PASSWORD) =
            send("POST", "/api/v1/auth/login", """{"loginId":"$id","password":"$password"}""", siteHeader(LoginSite.USER))

        private fun lastFailure(target: String? = memberId.toString()): AuditRow =
            rows { if (target == null) AuditLogTable.action eq "LOGIN" else AuditLogTable.targetId eq target }.last()

        @Test
        fun `비밀번호가 틀리면 대상 회원과 사유를 남긴다`() {
            assertThat(logIn(password = "WrongPass123!").statusCode()).isEqualTo(401)

            val row = lastFailure()
            assertThat(row.action to row.result).isEqualTo("LOGIN" to AuditResult.FAILURE)
            assertThat(row.actorId).isNull()
            assertThat(row.detail.path("reason").asString()).isEqualTo("BAD_CREDENTIAL_FAIL")
            assertThat(row.detail.has("loginIdHash")).isFalse()
        }

        @Test
        fun `정지된 회원이면 정지 사유로 남긴다`() {
            inTransaction { MemberEntity[memberId].status = MemberStatus.SUSPENDED }

            assertThat(logIn().statusCode()).isEqualTo(401)

            assertThat(lastFailure().detail.path("reason").asString()).isEqualTo("ACCOUNT_SUSPENDED_FAIL")
        }

        @Test
        fun `없는 아이디는 원문 대신 해시를 남기고 같은 아이디는 해시가 같다`() {
            repeat(2) { logIn(id = "MyPassword123!") }
            logIn(id = "another")

            val failures = rows { AuditLogTable.action eq "LOGIN" }.filter { it.targetId == null }.takeLast(3)
            val hashes = failures.map { it.detail.path("loginIdHash").asString() }
            assertThat(hashes[0]).hasSize(16).isEqualTo(hashes[1]).isNotEqualTo(hashes[2])
            assertThat(failures.joinToString()).doesNotContain("MyPassword123!", "another")
        }
    }

    @Nested
    @DisplayName("회원·권한 관리")
    inner class MemberManagement {

        @Test
        fun `역할을 바꾸면 한 사람과 전후 역할을 남긴다`() {
            assertOk(admin("PUT", "/authorization/members/$memberId/role", """{"roleName":"ADMIN_USER"}"""))

            val row = onlyRow()
            assertThat(row.action to row.targetId).isEqualTo("ROLE_CHANGE" to memberId.toString())
            assertThat(row.detail.path("before").asString()).isEqualTo("MEMBER")
            assertThat(row.detail.path("after").asString()).isEqualTo("ADMIN_USER")
        }

        @Test
        fun `역할의 권한을 바꾸면 할당과 해제를 남긴다`() {
            val permission = "P_${UUID.randomUUID().toString().take(8)}"
            val roleId = inTransaction {
                PermissionEntity.create(permission, "테스트 권한")
                role(MemberType.ADMIN_USER).id.value
            }

            assertThat(admin("POST", "/authorization/roles/$roleId/permissions", """{"permissionName":"$permission"}""").statusCode())
                .isEqualTo(201)
            assertOk(admin("DELETE", "/authorization/roles/$roleId/permissions/$permission"))

            assertThat(myRows().map { it.action }).containsExactly("ROLE_PERMISSION_ASSIGN", "ROLE_PERMISSION_REVOKE")
            assertThat(myRows()).allMatch { it.targetId == roleId.toString() && it.detail.path("permissionName").asString() == permission }
        }

        @Test
        fun `바꾸지 못하면 성공 기록을 남기지 않는다`() {
            assertThat(admin("PUT", "/authorization/members/$memberId/role", """{"roleName":"NO_SUCH"}""").statusCode()).isNotEqualTo(200)

            assertThat(myRows()).isEmpty()
        }

        @Test
        fun `관리자를 만들면 만든 사람을 남긴다`() {
            val newId = "adm_${UUID.randomUUID().toString().take(8)}"
            val body = """{"loginId":"$newId","password":"$PASSWORD","email":"$newId@example.com",
                "phoneNumber":"01012345678","memberType":"ADMIN_USER","memberName":"새관리자"}"""

            assertThat(admin("POST", "/members", body).statusCode()).isEqualTo(201)

            assertThat(onlyRow().action).isEqualTo("ADMIN_CREATE")
        }

        @Test
        fun `회원을 조회하거나 검색하면 대상과 조건 이름만 남기고 검색어는 남기지 않는다`() {
            val keyword = URLEncoder.encode("홍길동", Charsets.UTF_8)

            assertOk(admin("GET", "/members/$memberId"))
            assertOk(admin("GET", "/members/search?keyword=$keyword"))
            assertOk(admin("GET", "/users/search?keyword=$keyword&status=ACTIVE&size=1"))
            assertOk(admin("GET", "/members?size=1"))

            val rows = myRows()
            assertThat(rows.map { it.action }).containsExactly("MEMBER_VIEW", "MEMBER_SEARCH", "MEMBER_SEARCH", "MEMBER_SEARCH")
            assertThat(rows[0].targetId).isEqualTo(memberId.toString())
            assertThat(rows[1].detail.toString()).startsWith("""{"conditions":["keyword"],"count":""")
            assertThat(rows[2].detail.toString()).isEqualTo("""{"conditions":["keyword","status"],"count":1}""")
            assertThat(rows[3].detail.toString()).isEqualTo("""{"conditions":[],"count":1}""")
            assertThat(rows.joinToString()).doesNotContain("홍길동")
        }
    }

    @Nested
    @DisplayName("온라인 문의")
    inner class Inquiry {

        @Test
        fun `조회하거나 삭제하면 한 사람과 문의를 남긴다`() {
            val id = inTransaction {
                InquiryEntity.create(InquiryCreateRequest("홍길동", "010-1234-5678", "hong@example.com", "문의 내용", true), null).id.value
            }

            assertOk(admin("GET", "/content/inquiry?size=1"))
            assertOk(admin("GET", "/content/inquiry/$id"))
            assertOk(admin("DELETE", "/content/inquiry/$id"))

            val rows = myRows()
            assertThat(rows.map { it.action }).containsExactly("INQUIRY_SEARCH", "INQUIRY_VIEW", "INQUIRY_DELETE")
            assertThat(rows.map { it.targetId }).containsExactly(null, id.toString(), id.toString())
            assertThat(rows.joinToString()).doesNotContain("홍길동", "hong@example.com")
        }
    }

    @Nested
    @DisplayName("예약·계약 변경")
    inner class BusinessChange {

        @Test
        fun `예약의 담당자와 선점 기간과 상태를 바꾸면 전후 값을 남긴다`() {
            val id = saveReservation(saveStop())
            val assignee = UUID.randomUUID()
            val expiry = OffsetDateTime.now().plusDays(20)

            assertOk(admin("PUT", "/reservation/reservations/$id/assignee", """{"assigneeId":"$assignee"}"""))
            assertOk(admin("PUT", "/reservation/reservations/$id/hold", """{"holdExpiresAt":"$expiry"}"""))
            assertOk(admin("PUT", "/reservation/reservations/$id/status", """{"status":"CONSULTING","note":"고객 통화 내용"}"""))

            val rows = myRows()
            assertThat(rows.map { it.action })
                .containsExactly("RESERVATION_ASSIGN", "RESERVATION_HOLD_CHANGE", "RESERVATION_STATUS_CHANGE")
            assertThat(rows).allMatch { it.targetId == id.toString() }
            assertThat(rows[0].before("assigneeId") to rows[0].after("assigneeId")).isEqualTo(null to assignee.toString())
            assertThat(rows[1].before("holdExpiresAt")).isNotNull().isNotEqualTo(rows[1].after("holdExpiresAt"))
            assertThat(rows[2].before("status") to rows[2].after("status")).isEqualTo("PENDING" to "CONSULTING")
            assertThat(rows.joinToString()).doesNotContain("고객 통화 내용")
        }

        @Test
        fun `같은 담당자를 다시 배정하면 기록하지 않는다`() {
            val id = saveReservation(saveStop())
            val body = """{"assigneeId":"${UUID.randomUUID()}"}"""

            repeat(2) { assertOk(admin("PUT", "/reservation/reservations/$id/assignee", body)) }

            assertThat(myRows()).hasSize(1)
        }

        @Test
        fun `예약을 계약으로 바꾸면 만들어진 계약을 남긴다`() {
            val id = saveReservation(saveStop())
            admin("PUT", "/reservation/reservations/$id/status", """{"status":"CONSULTING"}""")

            assertOk(admin("POST", "/reservation/reservations/$id/complete-to-contract", contractBody(stopId = null)))

            val row = myRows().last()
            assertThat(row.action).isEqualTo("RESERVATION_COMPLETE")
            assertThat(row.before("status") to row.after("status")).isEqualTo("CONSULTING" to "COMPLETED")
            assertThat(row.after("contractId")).isNotNull()
        }

        @Test
        fun `계약을 만들고 상태와 납부를 바꾸면 금액과 전후 값을 남긴다`() {
            val created = admin("POST", "/contract", contractBody(saveStop()))
            assertOk(created)
            val id = jsonMapper.readTree(created.body()).path("data").path("id").asString()

            assertOk(admin("PUT", "/contract/$id/status", """{"status":"ACTIVE"}"""))
            assertOk(admin("PUT", "/contract/$id/payment-status", """{"paymentStatus":"PAID","paidAmount":900000}"""))

            val rows = myRows()
            assertThat(rows.map { it.action }).containsExactly("CONTRACT_CREATE", "CONTRACT_STATUS_CHANGE", "CONTRACT_PAYMENT_CHANGE")
            assertThat(rows).allMatch { it.targetId == id }
            assertThat(rows[0].detail.path("totalAmount").asString()).isEqualTo("1000000")
            assertThat(rows[0].detail.path("managerId").asString()).isEqualTo(adminId.toString())
            assertThat(rows[1].before("status") to rows[1].after("status")).isEqualTo("PENDING" to "ACTIVE")
            assertThat(rows[2].before("paymentStatus") to rows[2].after("paymentStatus")).isEqualTo("UNPAID" to "PAID")
            assertThat(rows[2].before("paidAmount") to rows[2].after("paidAmount")).isEqualTo(null to "900000")
        }

        private fun contractBody(stopId: UUID?): String {
            val start = OffsetDateTime.now().plusDays(1)
            val stop = stopId?.let { """"stopId":"$it",""" }.orEmpty()

            return """{$stop"contractName":"테스트 계약","totalAmount":1000000,"paymentCycle":"MONTHLY","paymentMethod":"CARD",
                "contractStartDate":"$start","contractEndDate":"${start.plusMonths(1)}"}"""
        }

        private fun saveStop(): UUID = inTransaction {
            val number = UUID.randomUUID().toString().take(8)
            val request = SimpleStopCreateRequest(number, "테스트 정류소", "126.9780", "37.5665", number, StopType.VILLAGE_BUS)
            StopEntity.createFromRequest(request, adminId).id.value
        }

        private fun saveReservation(stopId: UUID): UUID = inTransaction {
            ReservationEntity.create(
                memberId,
                stopId,
                1,
                OffsetDateTime.now(),
                LocalDate.now().plusDays(30),
                OffsetDateTime.now().plusDays(7),
            ).id.value
        }
    }

    @Nested
    @DisplayName("계약 판매 조건")
    inner class PricingPolicy {

        private val effectiveFrom = LocalDate.now(ZoneId.of("Asia/Seoul")).plusDays(500L + Random().nextInt(20_000))

        private fun body(firstTierMin: Int = 1) = """{"effectiveFrom":"$effectiveFrom","shortTermSurchargeMonthly":12345,
            "shortTermMaxMonths":5,"benefitMinMonths":12,"benefitMaxMonths":12,"freeDesignChangesPerYear":3,
            "terminationNoticeDays":17,"billingMonthsAfterTermination":2,"plans":[
            {"paymentPlan":"MONTHLY","bonusMonths":3,"discountTiers":[{"minPaidStops":$firstTierMin,"discountRate":0},
              {"minPaidStops":3,"discountRate":3}]},
            {"paymentPlan":"LUMP_SUM","bonusMonths":5,"discountTiers":[{"minPaidStops":1,"discountRate":11}]}]}"""

        @Test
        fun `판매 조건 판을 등록하고 지우면 판과 등록한 값을 남긴다`() {
            val created = admin("POST", "/contract/pricing-policies", body())
            assertOk(created)
            val id = jsonMapper.readTree(created.body()).path("data").path("id").asString()

            assertOk(admin("DELETE", "/contract/pricing-policies/$id"))

            val rows = myRows()
            assertThat(rows.map { it.action }).containsExactly("CONTRACT_PRICING_POLICY_CREATE", "CONTRACT_PRICING_POLICY_DELETE")
            assertThat(rows).allMatch { it.targetId == id }
            assertThat(rows).allMatch { it.detail.path("effectiveFrom").asString() == effectiveFrom.toString() }
            assertThat(rows[0].detail.path("terminationNoticeDays").asInt()).isEqualTo(17)
            assertThat(
                rows[1].detail.path("plans").toNodeList().map {
                    it.path("paymentPlan").asString()
                },
            ).containsExactly("MONTHLY", "LUMP_SUM")
            assertThat(rows[1].detail.path("plans").path(0).path("discountTiers").toNodeList().map { it.path("minPaidStops").asInt() })
                .containsExactly(1, 3)
            assertThat(rows[0].detail).describedAs("등록과 삭제 기록의 값 형식이 같다").isEqualTo(rows[1].detail)
            assertThat(rows[0].detail.path("shortTermSurchargeMonthly").asString()).isEqualTo("12345.00")
        }

        @Test
        fun `등록하지 못하면 기록하지 않는다`() {
            assertThat(admin("POST", "/contract/pricing-policies", body(firstTierMin = 2)).statusCode()).isEqualTo(400)

            assertThat(myRows()).isEmpty()
        }
    }

    @Nested
    @DisplayName("판매자·수수료 요율")
    inner class SalesCommission {

        private val start = LocalDate.now(SalesCalendar.ZONE).plusDays(1000L + kotlin.random.Random.nextLong(100_000))

        @Test
        fun `대행사를 등록하고 수정하면 등록 값과 같은 키의 전후 이름·상태를 남긴다`() {
            val name = "대행사-${UUID.randomUUID().toString().take(8)}"
            val created = admin("POST", "/sales/agency", """{"name":"$name"}""")
            val id = jsonMapper.readTree(created.body()).path("data").path("id").asString()

            assertThat(created.statusCode()).describedAs(created.body()).isEqualTo(201)
            assertOk(admin("PUT", "/sales/agency/$id", """{"name":"$name-2","status":"INACTIVE"}"""))
            assertOk(admin("PUT", "/sales/agency/$id", """{"name":"$name-2","status":"INACTIVE"}"""))

            val rows = myRows()
            assertThat(rows.map { it.action }).containsExactly("SALES_AGENCY_CREATE", "SALES_AGENCY_CHANGE")
            assertThat(rows).allMatch { it.targetId == id }
            assertThat(rows[0].keys()).containsExactlyInAnyOrder("name", "status")
            assertThat(rows[1].detail.path("before").propertyNames()).containsExactlyInAnyOrderElementsOf(rows[0].keys())
            assertThat(rows[0].value("status")).isEqualTo("ACTIVE")
            assertThat(rows[1].before("name") to rows[1].after("name")).isEqualTo(name to "$name-2")
            assertThat(rows[1].before("status") to rows[1].after("status")).isEqualTo("ACTIVE" to "INACTIVE")
        }

        @Test
        fun `판매자 유형 기간을 넣으면 새 기간 값과 자동으로 끝낸 이전 기간의 id와 종료일을 그 기간을 대상으로 남긴다`() {
            val seller = saveSeller()

            val first = admin("POST", "/sales/seller/$seller/type", """{"sellerType":"INCENTIVE","effectiveFrom":"$start"}""")
            val second = admin("POST", "/sales/seller/$seller/type", """{"sellerType":"SALARIED","effectiveFrom":"${start.plusDays(10)}"}""")
            assertThat(admin("POST", "/sales/seller/$seller/type", """{"sellerType":"INCENTIVE","effectiveFrom":"$start"}""").statusCode())
                .isEqualTo(409)

            val firstId = dataId(first)
            val secondId = dataId(second)
            val rows = myRows()
            assertThat(rows.map { it.action }).containsExactly("SELLER_TYPE_ADD", "SELLER_TYPE_ADD")
            assertThat(rows.map { it.targetId }).containsExactly(firstId, secondId)
            assertThat(rows.map { it.value("id") }).containsExactly(firstId, secondId)
            assertThat(rows).allMatch { it.value("memberId") == seller.toString() }
            assertThat(rows[0].value("sellerType") to rows[0].value("closedPeriodId")).isEqualTo("INCENTIVE" to null)
            assertThat(rows[1].value("sellerType") to rows[1].value("effectiveFrom")).isEqualTo("SALARIED" to start.plusDays(10).toString())
            assertThat(rows[1].value("closedPeriodId") to rows[1].value("closedPeriodTo")).isEqualTo(firstId to start.plusDays(9).toString())
        }

        @Test
        fun `판매자 유형 기간을 취소하면 취소한 기간 값과 다시 연 이전 기간의 id와 비운 종료일을 남기고 거절된 취소는 남기지 않는다`() {
            val seller = saveSeller()
            val first = admin("POST", "/sales/seller/$seller/type", """{"sellerType":"INCENTIVE","effectiveFrom":"$start"}""")
            val second = admin("POST", "/sales/seller/$seller/type", """{"sellerType":"SALARIED","effectiveFrom":"${start.plusDays(10)}"}""")
            val firstId = dataId(first)
            val secondId = dataId(second)

            val notLast = admin("DELETE", "/sales/seller/$seller/type/$firstId")
            val cancelled = admin("DELETE", "/sales/seller/$seller/type/$secondId")

            assertThat(notLast.statusCode() to jsonMapper.readTree(notLast.body()).path("code").asString()).isEqualTo(409 to "A0045")
            assertOk(cancelled)
            val data = jsonMapper.readTree(cancelled.body()).path("data")
            assertThat(data.path("cancelled").path("id").asString()).isEqualTo(secondId)
            assertThat(data.path("reopened").path("id").asString()).isEqualTo(firstId)
            assertThat(data.path("reopened").has("effectiveTo")).describedAs(cancelled.body()).isFalse()
            val rows = myRows()
            assertThat(rows.map { it.action }).containsExactly("SELLER_TYPE_ADD", "SELLER_TYPE_ADD", "SELLER_TYPE_CANCEL")
            val cancel = rows[2]
            assertThat(cancel.targetId to cancel.value("id")).isEqualTo(secondId to secondId)
            assertThat(cancel.value("memberId") to cancel.value("sellerType")).isEqualTo(seller.toString() to "SALARIED")
            assertThat(cancel.value("reopenedPeriodId") to cancel.value("reopenedPeriodTo")).isEqualTo(firstId to start.plusDays(9).toString())
        }

        @Test
        fun `판매자 유형 기간의 등록과 취소는 detail 키 집합이 각 형식과 같다`() {
            val seller = saveSeller()
            val periodKeys = listOf("id", "memberId", "sellerType", "effectiveFrom", "effectiveTo")
            val first = admin("POST", "/sales/seller/$seller/type", """{"sellerType":"INCENTIVE","effectiveFrom":"$start"}""")
            val second = admin("POST", "/sales/seller/$seller/type", """{"sellerType":"SALARIED","effectiveFrom":"${start.plusDays(10)}"}""")
            assertOk(admin("DELETE", "/sales/seller/$seller/type/${dataId(second)}"))
            assertOk(admin("DELETE", "/sales/seller/$seller/type/${dataId(first)}"))

            val rows = myRows()
            assertThat(rows.map { it.action }).containsExactly("SELLER_TYPE_ADD", "SELLER_TYPE_ADD", "SELLER_TYPE_CANCEL", "SELLER_TYPE_CANCEL")
            rows.filter { it.action == "SELLER_TYPE_ADD" }.forEach {
                assertThat(it.keys()).containsExactlyInAnyOrderElementsOf(periodKeys + listOf("closedPeriodId", "closedPeriodTo"))
            }
            rows.filter { it.action == "SELLER_TYPE_CANCEL" }.forEach {
                assertThat(it.keys()).containsExactlyInAnyOrderElementsOf(periodKeys + listOf("reopenedPeriodId", "reopenedPeriodTo"))
            }
            assertThat(rows[3].value("reopenedPeriodId") to rows[3].value("reopenedPeriodTo")).isEqualTo(null to null)
        }

        @Test
        fun `요율표와 할증 자치구와 대행사 요율을 등록하면 새 판을 대상으로 새 판 값과 대신한 이전 판 id를 남기고 거절된 등록은 남기지 않는다`() {
            val agency = admin("POST", "/sales/agency", """{"name":"대행사-${UUID.randomUUID().toString().take(8)}"}""")
            val agencyId = dataId(agency)
            fun salaried(from: Any, baseRate: String) =
                """{"sellerType":"SALARIED","effectiveFrom":"$from","baseRate":$baseRate,"premiumRate":2.22,""" +
                    """"lowTierCount":2,"lowTierRate":0.5,"premiumCountsTowardTier":false}"""

            assertThat(admin("POST", "/commission/rate-table", salaried(start, "1.11")).statusCode()).isEqualTo(201)
            assertThat(admin("POST", "/commission/rate-table", salaried(start.plusDays(1), "3.33")).statusCode()).isEqualTo(201)
            assertThat(
                admin(
                    "POST",
                    "/commission/rate-table",
                    """{"sellerType":"SALARIED","effectiveFrom":"$start","baseRate":1.11,"premiumRate":2.22}""",
                ).statusCode(),
            )
                .isEqualTo(400)
            assertThat(
                admin(
                    "POST",
                    "/commission/premium-district",
                    """{"effectiveFrom":"$start","districts":[{"sidoCode":"11","sigunguCode":"11110"}]}""",
                )
                    .statusCode(),
            ).isEqualTo(201)
            assertThat(
                admin("POST", "/commission/agency/$agencyId/rate", """{"rate":1.11,"effectiveFrom":"$start"}""").statusCode(),
            ).isEqualTo(201)
            assertThat(
                admin("POST", "/commission/agency/$agencyId/rate", """{"rate":2.22,"effectiveFrom":"${start.plusDays(1)}"}""").statusCode(),
            )
                .isEqualTo(201)

            val rows = myRows().filterNot { it.action == "SALES_AGENCY_CREATE" }
            assertThat(rows.map { it.action }).containsExactly(
                "COMMISSION_RATE_TABLE_CREATE",
                "COMMISSION_RATE_TABLE_CREATE",
                "COMMISSION_PREMIUM_DISTRICT_CREATE",
                "SALES_AGENCY_RATE_CREATE",
                "SALES_AGENCY_RATE_CREATE",
            )
            assertThat(rows).allMatch { it.targetId != null && it.targetId == it.value("id") }
            rows.take(2).forEach {
                assertThat(it.keys()).containsExactlyInAnyOrder(
                    "id", "sellerType", "effectiveFrom", "revision", "baseRate", "premiumRate",
                    "lowTierCount", "lowTierRate", "premiumCountsTowardTier", "supersededId",
                )
            }
            assertThat(rows[2].keys()).containsExactlyInAnyOrder("id", "effectiveFrom", "revision", "districts", "supersededId")
            rows.takeLast(2).forEach {
                assertThat(it.keys()).containsExactlyInAnyOrder("id", "agencyId", "rate", "effectiveFrom", "revision", "supersededId")
            }
            assertThat(rows[1].value("supersededId")).isEqualTo(rows[0].value("id"))
            assertThat(rows[0].value("revision")).isEqualTo("1")
            assertThat(rows[1].value("baseRate") to rows[1].value("lowTierCount")).isEqualTo("3.33" to "2")
            assertThat(rows[1].value("premiumCountsTowardTier")).isEqualTo("false")
            val districts = rows[2].detail.path("districts").toList().map {
                "${it.path("sidoCode").asString()}/${it.path("sigunguCode").asString()}"
            }
            assertThat(districts).containsExactly("11/11110")
            assertThat(rows.takeLast(2)).allMatch { it.value("agencyId") == agencyId }
            assertThat(rows[3].value("rate") to rows[3].value("supersededId")).isEqualTo("1.11" to null)
            assertThat(rows[4].value("rate") to rows[4].value("supersededId")).isEqualTo("2.22" to rows[3].value("id"))
        }

        @Test
        fun `요율 묶음을 등록하면 만들어진 판마다 단건 등록과 같은 형식으로 하나씩 남기고 거절된 묶음은 남기지 않는다`() {
            val incentive = """{"baseRate":1.11,"premiumRate":2.22}"""
            val salaried = """{"baseRate":1.11,"premiumRate":2.22,"lowTierCount":2,"lowTierRate":0.5,"premiumCountsTowardTier":false}"""
            val all = admin(
                "POST",
                "/commission/policy-versions",
                """{"effectiveFrom":"$start","incentive":$incentive,"salaried":$salaried,"premiumDistricts":[{"sidoCode":"11","sigunguCode":"11110"}]}""",
            )
            val salariedOnly = admin("POST", "/commission/policy-versions", """{"effectiveFrom":"$start","salaried":$salaried}""")
            val rejected =
                admin("POST", "/commission/policy-versions", """{"effectiveFrom":"$start","incentive":$incentive,"salaried":$incentive}""")
            val empty = admin("POST", "/commission/policy-versions", """{"effectiveFrom":"$start"}""")

            assertThat(listOf(all, salariedOnly).map { it.statusCode() }).containsOnly(201)
            assertThat(listOf(rejected, empty).map { it.statusCode() }).containsOnly(400)
            val data = jsonMapper.readTree(all.body()).path("data")
            val rows = myRows()
            assertThat(rows.map { it.action }).containsExactly(
                "COMMISSION_RATE_TABLE_CREATE",
                "COMMISSION_RATE_TABLE_CREATE",
                "COMMISSION_PREMIUM_DISTRICT_CREATE",
                "COMMISSION_RATE_TABLE_CREATE",
            )
            assertThat(rows).allMatch { it.targetId != null && it.targetId == it.value("id") }
            assertThat(rows.map { it.targetId }.take(3)).containsExactly(
                data.path("incentive").path("id").asString(),
                data.path("salaried").path("id").asString(),
                data.path("premiumDistricts").path("id").asString(),
            )
            listOf(rows[0], rows[1], rows[3]).forEach {
                assertThat(it.keys()).containsExactlyInAnyOrder(
                    "id", "sellerType", "effectiveFrom", "revision", "baseRate", "premiumRate",
                    "lowTierCount", "lowTierRate", "premiumCountsTowardTier", "supersededId",
                )
            }
            assertThat(rows[2].keys()).containsExactlyInAnyOrder("id", "effectiveFrom", "revision", "districts", "supersededId")
            assertThat(rows.take(2).map { it.value("sellerType") }).containsExactly("INCENTIVE", "SALARIED")
            assertThat(rows[3].value("supersededId") to rows[3].value("revision")).isEqualTo(rows[1].value("id") to "2")
        }

        @Test
        fun `판매자 목록을 조회하면 회원 검색과 같이 조건 이름과 건수만 남기고 검색어는 남기지 않는다`() {
            val keyword = "sel_${UUID.randomUUID().toString().take(6)}"

            assertOk(admin("GET", "/sales/sellers?keyword=$keyword&sellerType=NONE&size=1"))
            assertOk(admin("GET", "/sales/sellers?date=$start"))

            val rows = myRows()
            assertThat(rows.map { it.action to it.targetId }).containsExactly("MEMBER_SEARCH" to null, "MEMBER_SEARCH" to null)
            assertThat(rows[0].detail.toString()).isEqualTo("""{"conditions":["sellerType","keyword"],"count":0}""")
            assertThat(rows[1].detail.path("conditions").toList().map { it.asString() }).containsExactly("date")
            assertThat(rows.joinToString()).doesNotContain(keyword)
        }

        private fun saveSeller(): UUID = inTransaction {
            val loginId = "sel_${UUID.randomUUID().toString().take(8)}"
            val member = MemberEntity.createAdmin(loginId, "encoded", "$loginId@example.com", "01012345678", "판매자")
            MemberRoleEntity.create(member, role(MemberType.ADMIN_USER))
            member.id.value
        }

        private fun dataId(response: HttpResponse<String>): String {
            assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(201)

            return jsonMapper.readTree(response.body()).path("data").path("id").asString()
        }
    }

    private data class AuditRow(
        val actorId: String?,
        val action: String,
        val targetId: String?,
        val result: AuditResult,
        val detail: JsonNode,
    ) {

        fun before(name: String): String? = detail.path("before").path(name).takeUnless { it.isNull }?.asString()

        fun after(name: String): String? = detail.path("after").path(name).takeUnless { it.isNull }?.asString()

        fun value(name: String): String? = detail.path(name).takeUnless { it.isNull || it.isMissingNode }?.asString()

        fun keys(): Set<String> = detail.propertyNames().toSet()
    }

    private fun rows(condition: () -> Op<Boolean>): List<AuditRow> = inTransaction {
        AuditLogTable.selectAll().where { condition() }.orderBy(AuditLogTable.id).map {
            AuditRow(
                it[AuditLogTable.actorId],
                it[AuditLogTable.action],
                it[AuditLogTable.targetId],
                it[AuditLogTable.result],
                jsonMapper.readTree(it[AuditLogTable.detail] ?: "{}"),
            )
        }
    }

    private fun myRows(): List<AuditRow> = rows { AuditLogTable.actorId eq adminId.toString() }

    private fun onlyRow(): AuditRow = myRows().single()

    private fun assertOk(response: HttpResponse<String>) =
        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(200)

    private fun role(type: MemberType): RoleEntity =
        RoleEntity.find { RoleTable.name eq type.name }.firstOrNull() ?: RoleEntity.create(type.name, type.displayName)

    private val session by lazy {
        val permissions = setOf(Permission.READ, Permission.WRITE, Permission.MANAGE)
        sessionRepository.logIn(MemberPrincipal(adminId, MemberType.ADMIN_MASTER, true, permissions, LoginSite.ADMIN))
    }

    private fun admin(
        method: String,
        path: String,
        body: String? = null,
    ) = send(method, "/api/v1/admin$path", body, session)

    private fun send(
        method: String,
        path: String,
        body: String?,
        headers: Map<String, String>,
    ): HttpResponse<String> {
        val publisher = body?.let { HttpRequest.BodyPublishers.ofString(it) } ?: HttpRequest.BodyPublishers.noBody()
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port$path"))
            .header("Content-Type", "application/json")
            .method(method, publisher)
        headers.forEach { (name, value) -> request.header(name, value) }

        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun <T : Any> inTransaction(block: () -> T): T = TransactionTemplate(transactionManager).execute { block() }

    private companion object {

        const val PASSWORD = "DummyPass123!"
    }

    private fun JsonNode.toNodeList(): List<JsonNode> = (0 until size()).map { get(it) }
}
