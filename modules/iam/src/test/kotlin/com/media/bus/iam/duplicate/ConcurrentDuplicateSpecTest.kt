package com.media.bus.iam.duplicate

import com.media.bus.common.exceptions.BaseException
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.iam.admin.dto.CreateAdminMemberRequest
import com.media.bus.iam.admin.entity.CommissionRateHistoryTable
import com.media.bus.iam.admin.entity.ManagerCommissionTable
import com.media.bus.iam.admin.facade.AdminMemberFacade
import com.media.bus.iam.auth.entity.MemberRoleTable
import com.media.bus.iam.auth.entity.RoleEntity
import com.media.bus.iam.auth.entity.RoleTable
import com.media.bus.iam.member.entity.MemberTable
import com.media.bus.iam.partner.dto.CreatePartnerAccountRequest
import com.media.bus.iam.partner.entity.SalesAgencyMemberTable
import com.media.bus.iam.partner.facade.PartnerAccountFacade
import com.media.bus.iam.sales.entity.SalesAgencyEntity
import com.media.bus.iam.sales.entity.SalesAgencyTable
import com.media.bus.iam.sales.zone.dto.CreateSalesZoneRequest
import com.media.bus.iam.sales.zone.entity.SalesZoneDistrictTable
import com.media.bus.iam.sales.zone.entity.SalesZoneEntity
import com.media.bus.iam.sales.zone.entity.SalesZoneTable
import com.media.bus.iam.sales.zone.entity.enums.ZoneType
import com.media.bus.iam.sales.zone.facade.AdminSalesZoneFacade
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.catchThrowable
import org.jetbrains.exposed.v1.core.DatabaseConfig
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.springframework.jdbc.datasource.DriverManagerDataSource
import java.sql.SQLException
import java.util.*

/** 등록 중 유니크 위반이 아닌 DB 오류는 중복 코드로 바꾸지 않고 그대로 올라가는지 H2로 확인한다. DB가 정해 둔 이름을 CHECK 제약으로 거절하게 해 오류를 낸다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("동시 중복 등록 - 유니크 위반이 아닌 DB 오류")
class ConcurrentDuplicateSpecTest {

    private val url = "jdbc:h2:mem:dup_${UUID.randomUUID().toString().take(8)};MODE=PostgreSQL;DB_CLOSE_DELAY=-1"
    private val db = Database.connect(url = url, driver = "org.h2.Driver", databaseConfig = DatabaseConfig { defaultMaxAttempts = 1 })

    init {
        transaction(db) {
            exec("CREATE SCHEMA IF NOT EXISTS auth")
            SchemaUtils.create(
                MemberTable, RoleTable, MemberRoleTable, SalesAgencyTable, SalesAgencyMemberTable, SalesZoneTable, SalesZoneDistrictTable,
                ManagerCommissionTable, CommissionRateHistoryTable,
            )
            exec("ALTER TABLE auth.member ADD CONSTRAINT ck_test_member_name CHECK (member_name <> '$REJECTED_MEMBER_NAME')")
            exec("ALTER TABLE auth.sales_zone ADD CONSTRAINT ck_test_zone_name CHECK (\"name\" <> '$REJECTED_ZONE_NAME')")
            listOf(MemberType.PARTNER, MemberType.ADMIN_USER, MemberType.ADMIN_MASTER).forEach { RoleEntity.create(it.name, it.displayName) }
        }
    }

    private val adminId = transaction(db) { saveActiveMaster() }
    private val agencyId = transaction(db) { SalesAgencyEntity.create("테스트파트너-${UUID.randomUUID()}", adminId).id.value }
    private val context = duplicateTestContext(DriverManagerDataSource(url, "", ""))
    private val zoneFacade = context.getBean(AdminSalesZoneFacade::class.java)
    private val partnerFacade = context.getBean(PartnerAccountFacade::class.java)
    private val adminFacade = context.getBean(AdminMemberFacade::class.java)

    @AfterAll
    fun tearDown() {
        context.close()
    }

    @Test
    fun `판매 구역을 만들 때 유니크 위반이 아닌 DB 오류는 업무 코드로 바꾸지 않고 그대로 올라간다`() {
        val failure = catchThrowable { zoneFacade.create(adminId, CreateSalesZoneRequest(REJECTED_ZONE_NAME, ZoneType.STAFF, null)) }

        assertPassedThrough(failure)
    }

    @Test
    fun `판매 구역 이름을 바꿀 때 유니크 위반이 아닌 DB 오류는 업무 코드로 바꾸지 않고 그대로 올라간다`() {
        val zoneId = transaction(db) { SalesZoneEntity.create("구역-${UUID.randomUUID()}", ZoneType.STAFF, null, adminId).id.value }

        val failure = catchThrowable { zoneFacade.rename(adminId, zoneId, REJECTED_ZONE_NAME) }

        assertPassedThrough(failure)
    }

    @Test
    fun `파트너 계정을 만들 때 유니크 위반이 아닌 DB 오류는 업무 코드로 바꾸지 않고 그대로 올라간다`() {
        val loginId = newLoginId()

        val failure = catchThrowable {
            partnerFacade.create(
                adminId,
                agencyId,
                CreatePartnerAccountRequest(loginId, PASSWORD, "$loginId@example.com", "01012345678", REJECTED_MEMBER_NAME),
            )
        }

        assertPassedThrough(failure)
    }

    @Test
    fun `관리자 계정을 등록할 때 유니크 위반이 아닌 DB 오류는 업무 코드로 바꾸지 않고 그대로 올라간다`() {
        val loginId = newLoginId()

        val failure = catchThrowable {
            adminFacade.createAdminMember(
                adminId,
                CreateAdminMemberRequest(loginId, PASSWORD, "$loginId@example.com", "01012345678", MemberType.ADMIN_USER, REJECTED_MEMBER_NAME),
            )
        }

        assertPassedThrough(failure)
    }

    /** 업무 예외(결과 코드)로 바뀌지 않았고, 원인에 DB가 돌려준 CHECK 위반이 그대로 남아 있다 */
    private fun assertPassedThrough(failure: Throwable?) {
        assertThat(failure).isNotNull().isNotInstanceOf(BaseException::class.java)
        assertThat(generateSequence(failure) { it.cause }.filterIsInstance<SQLException>().map { it.sqlState }.toList())
            .contains(H2_CHECK_VIOLATION)
    }

    private fun newLoginId(): String = "dup" + UUID.randomUUID().toString().replace("-", "").take(12)

    private companion object {

        const val PASSWORD = "Test1234!"
        const val REJECTED_MEMBER_NAME = "거절될이름"
        const val REJECTED_ZONE_NAME = "거절될 구역"
        const val H2_CHECK_VIOLATION = "23513"
    }
}
