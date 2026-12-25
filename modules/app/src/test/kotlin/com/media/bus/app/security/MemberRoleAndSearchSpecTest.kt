package com.media.bus.app.security

import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.iam.admin.entity.CommissionRateHistoryEntity
import com.media.bus.iam.admin.entity.CommissionRateHistoryTable
import com.media.bus.iam.admin.entity.ManagerCommissionEntity
import com.media.bus.iam.admin.entity.ManagerCommissionTable
import com.media.bus.iam.admin.entity.enums.CommissionChangeType
import com.media.bus.iam.member.entity.MemberTable
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import java.math.BigDecimal
import java.net.http.HttpResponse
import java.util.*

/** 회원 역할 변경의 기본 정산 비율과 회원 검색의 사업자번호 조건을 실제 요청과 DB로 확인한다 */
@BusAppContextTest
@Import(PartnerApiTestConfig::class)
@DisplayName("회원 역할 변경과 회원 검색")
class MemberRoleAndSearchSpecTest {

    @Autowired
    private lateinit var api: PartnerApiFixture

    @BeforeEach
    fun setUp() = api.prepareTables()

    @Nested
    @DisplayName("역할 변경")
    inner class ChangeRole {

        @Test
        fun `없는 회원의 역할을 바꾸면 A0010이다`() =
            api.assertRejected(changeRole(UUID.randomUUID(), MemberType.ADMIN_USER), 404, "A0010")

        @ParameterizedTest
        @CsvSource(
            "MEMBER, ADMIN_USER",
            "MEMBER, ADMIN_DEVELOPER",
            "MEMBER, ADMIN_MASTER",
            "BUSINESS, ADMIN_USER",
        )
        fun `관리자 유형으로 바꾸면 기본 정산 비율 10퍼센트와 이력 한 줄을 만든다`(from: MemberType, to: MemberType) {
            val memberId = api.saveMember(from).id

            api.assertSuccess(changeRole(memberId, to))

            assertThat(api.roleOf(memberId)).isEqualTo(to.name)
            assertThat(ratesOf(memberId).single()).isEqualByComparingTo("10.00")
            val history = historyOf(memberId).single()
            assertThat(history.type).isEqualTo(CommissionChangeType.DEFAULT_RATE)
            assertThat(history.previousRate).isNull()
            assertThat(history.newRate).isEqualByComparingTo("10.00")
        }

        @Test
        fun `기본 정산 비율이 이미 있으면 값과 이력을 그대로 둔다`() {
            val memberId = api.saveMember(MemberType.MEMBER).id
            api.inTransaction { ManagerCommissionEntity.create(memberId, BigDecimal("12.34")) }

            api.assertSuccess(changeRole(memberId, MemberType.ADMIN_USER))

            assertThat(api.roleOf(memberId)).isEqualTo(MemberType.ADMIN_USER.name)
            assertThat(ratesOf(memberId).single()).isEqualByComparingTo("12.34")
            assertThat(historyOf(memberId)).isEmpty()
        }

        @ParameterizedTest
        @CsvSource("MEMBER, BUSINESS", "BUSINESS, MEMBER", "ADMIN_USER, MEMBER")
        fun `관리자가 아닌 유형으로 바꾸면 기본 정산 비율을 만들지 않는다`(from: MemberType, to: MemberType) {
            val memberId = api.saveMember(from).id

            api.assertSuccess(changeRole(memberId, to))

            assertThat(api.roleOf(memberId)).isEqualTo(to.name)
            assertThat(ratesOf(memberId)).isEmpty()
            assertThat(historyOf(memberId)).isEmpty()
        }

        private fun changeRole(memberId: UUID, to: MemberType): HttpResponse<String> =
            api.send("PUT", "/admin/authorization/members/$memberId/role", api.admin().headers, """{"roleName":"$to"}""")

        private fun ratesOf(memberId: UUID): List<BigDecimal> = api.inTransaction {
            ManagerCommissionEntity.find { ManagerCommissionTable.memberId eq memberId }.map { it.commissionRate }
        }

        private fun historyOf(memberId: UUID): List<RateHistory> = api.inTransaction {
            CommissionRateHistoryEntity.find { CommissionRateHistoryTable.memberId eq memberId }
                .map { RateHistory(it.changeType, it.previousRate, it.newRate) }
        }
    }

    @Nested
    @DisplayName("사업자번호 검색")
    inner class SearchByBusinessNumber {

        private lateinit var keyword: String
        private lateinit var numbered: UUID
        private lateinit var unnumbered: UUID

        @BeforeEach
        fun saveMembers() {
            keyword = "biz${UUID.randomUUID().toString().replace("-", "")}"
            numbered = saveBusiness("$keyword.1@example.com", BUSINESS_NUMBER)
            unnumbered = saveBusiness("$keyword.2@example.com", null)
        }

        @ParameterizedTest
        @ValueSource(strings = ["", "%20", "%20%20%20"])
        fun `빈 문자열이나 공백이면 조건이 없는 것과 같다`(businessNumber: String) {
            val found = search("&businessNumber=$businessNumber")

            assertThat(found).isEqualTo(search(""))
            assertThat(found.memberIds).containsExactlyInAnyOrder(numbered, unnumbered)
            assertThat(found.totalCount).isEqualTo(2L)
        }

        @Test
        fun `값이 있으면 그 사업자번호의 회원만 찾는다`() {
            assertThat(search("&businessNumber=$BUSINESS_NUMBER").memberIds).containsExactly(numbered)
        }

        private fun saveBusiness(savedEmail: String, savedNumber: String?): UUID {
            val memberId = api.saveMember(MemberType.BUSINESS).id
            api.inTransaction {
                MemberTable.update({ MemberTable.id eq memberId }) {
                    it[MemberTable.email] = savedEmail
                    it[MemberTable.businessNumber] = savedNumber
                }
            }

            return memberId
        }

        private fun search(condition: String): Found {
            val response = api.send("GET", "/admin/users/search?keyword=$keyword$condition", api.admin().headers)
            api.assertSuccess(response)
            val page = api.data(response)

            return Found(
                page.path("items").toList().map { UUID.fromString(it.path("memberId").asString()) },
                page.path("totalCnt").asLong(),
            )
        }
    }

    /** 정산 비율 이력 한 줄 */
    private data class RateHistory(
        val type: CommissionChangeType,
        val previousRate: BigDecimal?,
        val newRate: BigDecimal,
    )

    /** 회원 검색 결과 */
    private data class Found(
        val memberIds: List<UUID>,
        val totalCount: Long,
    )

    private companion object {

        const val BUSINESS_NUMBER = "000-00-00000"
    }
}
