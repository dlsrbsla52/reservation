package com.media.bus.iam.sales

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.result.Result
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.iam.admin.entity.ContractCommissionOverrideTable
import com.media.bus.iam.admin.repository.ContractCommissionOverrideRepository
import com.media.bus.iam.auth.entity.MemberRoleEntity
import com.media.bus.iam.auth.entity.MemberRoleTable
import com.media.bus.iam.auth.entity.RoleEntity
import com.media.bus.iam.auth.entity.RoleTable
import com.media.bus.iam.auth.repository.MemberRoleRepository
import com.media.bus.iam.auth.service.RoleResolutionService
import com.media.bus.iam.member.entity.MemberEntity
import com.media.bus.iam.member.entity.MemberTable
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import com.media.bus.iam.member.repository.MemberRepository
import com.media.bus.iam.port.RegionLookupPort
import com.media.bus.iam.port.dto.stop.RegionInfo
import com.media.bus.iam.sales.entity.*
import com.media.bus.iam.sales.repository.*
import com.media.bus.iam.sales.service.CommissionPolicyQueryService
import com.media.bus.iam.sales.service.CommissionRateService
import com.media.bus.iam.sales.service.SalesAgencyRateService
import com.media.bus.iam.sales.service.SalesCalendar
import com.media.bus.iam.sales.service.SellerTypeService
import io.mockk.every
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.time.Clock
import java.time.LocalDate
import java.time.LocalTime
import java.util.*

/** 한국 날짜 today 정오에 멈춘 판매 달력. 자정·월말에 돌아도 결과가 같다 */
fun salesCalendarOn(today: LocalDate): SalesCalendar =
    SalesCalendar(Clock.fixed(today.atTime(LocalTime.NOON).atZone(SalesCalendar.ZONE).toInstant(), SalesCalendar.ZONE))

/** 저장소를 실제 객체로 묶은 정산용 조회 서비스 */
fun commissionPolicyQueryService(): CommissionPolicyQueryService = CommissionPolicyQueryService(
    CommissionRateTableRepository(),
    CommissionPremiumDistrictRepository(),
    SalesAgencyRateRepository(),
    SellerTypePeriodRepository(),
    ContractCommissionOverrideRepository(),
)

/** 저장소를 실제 객체로 묶은 판매자 유형 서비스 */
fun sellerTypeService(calendar: SalesCalendar): SellerTypeService = SellerTypeService(
    SellerTypePeriodRepository(),
    RoleResolutionService(MemberRoleRepository()),
    MemberRepository(),
    commissionPolicyQueryService(),
    calendar,
)

val TEST_REGIONS: List<RegionInfo> = listOf(
    RegionInfo("SIDO-A", "시도A", RegionInfo.SIDO, null, true),
    RegionInfo("SIDO-B", "시도B", RegionInfo.SIDO, null, true),
    RegionInfo("GU-1", "구1", RegionInfo.SIGUNGU, "SIDO-A", true),
    RegionInfo("GU-2", "구2", RegionInfo.SIGUNGU, "SIDO-A", true),
    RegionInfo("GU-3", "구3", RegionInfo.SIGUNGU, "SIDO-B", true),
    RegionInfo("GU-9", "구9", RegionInfo.SIGUNGU, "SIDO-A", false),
)

/** 코드로 지역을 찾으면 regions에서 돌려주는 지역 조회 포트 */
fun regionPortOf(regions: List<RegionInfo> = TEST_REGIONS): RegionLookupPort = mockk {
    every { getRegionsByCodes(any()) } answers { firstArg<Collection<String>>().toSet().let { codes -> regions.filter { it.code in codes } } }
}

/** 저장소를 실제 객체로 묶은 요율표·할증 자치구 판 서비스. 지역 확인은 regionPort가 한다 */
fun commissionRateService(calendar: SalesCalendar, regionPort: RegionLookupPort = regionPortOf()): CommissionRateService =
    CommissionRateService(CommissionRateTableRepository(), CommissionPremiumDistrictRepository(), calendar, regionPort)

/** 저장소를 실제 객체로 묶은 대행사 요율 판 서비스 */
fun salesAgencyRateService(calendar: SalesCalendar): SalesAgencyRateService =
    SalesAgencyRateService(SalesAgencyRepository(), SalesAgencyRateRepository(), calendar)

/** 판매·수수료 테스트용 H2 DB. 테스트마다 이름이 다른 메모리 DB를 쓰고, H2에 없는 PostgreSQL 잠금 함수는 아무 일도 하지 않는 함수로 대신한다 */
class SalesTestDatabase {

    val db: Database = Database.connect(
        url = "jdbc:h2:mem:sales_${UUID.randomUUID().toString().take(8)};MODE=PostgreSQL;DB_CLOSE_DELAY=-1;" +
            "INIT=CREATE ALIAS IF NOT EXISTS pg_advisory_xact_lock FOR 'java.lang.Math.abs(long)'",
        driver = "org.h2.Driver",
    )

    init {
        transaction(db) {
            exec("CREATE SCHEMA IF NOT EXISTS auth")
            SchemaUtils.create(
                MemberTable, RoleTable, MemberRoleTable, SalesAgencyTable, SellerTypePeriodTable, CommissionRateTableTable,
                CommissionPremiumDistrictVersionTable, CommissionPremiumDistrictTable, SalesAgencyRateTable,
                ContractCommissionOverrideTable,
            )
        }
    }

    fun <T> tx(block: () -> T): T = transaction(db) { block() }

    /** 역할이 있는 회원을 만든다 */
    fun saveMember(
        type: MemberType,
        status: MemberStatus = MemberStatus.ACTIVE,
        name: String = "테스트",
    ): UUID = tx {
        val loginId = "u_${UUID.randomUUID().toString().take(8)}"
        val member = MemberEntity.create(loginId, "encoded", "$loginId@example.com", "01012345678", null, name)
        member.status = status
        val role = RoleEntity.find { RoleTable.name eq type.name }.firstOrNull() ?: RoleEntity.create(type.name, type.displayName)
        MemberRoleEntity.create(member, role)
        member.id.value
    }

    /** 대행사를 만든다 */
    fun saveAgency(adminId: UUID): UUID = tx { SalesAgencyEntity.create("대행사-${UUID.randomUUID().toString().take(8)}", adminId).id.value }

    /** 트랜잭션 안에서 던진 업무 예외의 결과 코드를 확인한다 */
    fun assertRejected(expected: Result, block: () -> Unit) {
        assertThatThrownBy { tx(block) }
            .isInstanceOf(BusinessException::class.java)
            .extracting("result")
            .isEqualTo(expected)
    }
}
