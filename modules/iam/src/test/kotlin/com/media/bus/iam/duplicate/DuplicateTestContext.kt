package com.media.bus.iam.duplicate

import com.media.bus.contract.entity.member.MemberType
import com.media.bus.iam.admin.facade.AdminMemberFacade
import com.media.bus.iam.admin.guard.AdminRegisterRequestValidator
import com.media.bus.iam.admin.service.AdminCommissionService
import com.media.bus.iam.admin.service.AdminMemberService
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.audit.service.AuditLogWriter
import com.media.bus.iam.auth.entity.MemberRoleEntity
import com.media.bus.iam.auth.entity.RoleEntity
import com.media.bus.iam.auth.entity.RoleTable
import com.media.bus.iam.auth.guard.ActiveMasterGuard
import com.media.bus.iam.auth.service.PasswordVerifier
import com.media.bus.iam.auth.service.RoleResolutionService
import com.media.bus.iam.auth.session.LoginSessionService
import com.media.bus.iam.member.entity.MemberEntity
import com.media.bus.iam.partner.facade.PartnerAccountFacade
import com.media.bus.iam.partner.service.PartnerAccountService
import com.media.bus.iam.port.RegionLookupPort
import com.media.bus.iam.sales.service.SalesCalendar
import com.media.bus.iam.sales.zone.facade.AdminSalesZoneFacade
import com.media.bus.iam.sales.zone.service.SalesZoneService
import io.mockk.every
import io.mockk.mockk
import org.jetbrains.exposed.v1.core.DatabaseConfig
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.spring7.transaction.ExposedSpringTransactionAttributeSource
import org.jetbrains.exposed.v1.spring7.transaction.SpringTransactionManager
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.ComponentScan
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.EnableTransactionManagement
import java.util.*
import java.util.function.Supplier
import javax.sql.DataSource

/** 판매 구역·파트너 계정·관리자 계정 등록을 운영처럼 Facade와 Spring 트랜잭션(요청마다 따로 커밋, 재시도 없음)으로 띄우는 설정 */
@Configuration(proxyBeanMethods = false)
@EnableTransactionManagement
@ComponentScan(
    basePackages = [
        "com.media.bus.iam.member.repository",
        "com.media.bus.iam.auth.repository",
        "com.media.bus.iam.admin.repository",
        "com.media.bus.iam.partner.repository",
        "com.media.bus.iam.sales.repository",
        "com.media.bus.iam.sales.zone.repository",
    ],
)
@Import(
    AdminSalesZoneFacade::class,
    SalesZoneService::class,
    PartnerAccountFacade::class,
    PartnerAccountService::class,
    AdminMemberFacade::class,
    AdminMemberService::class,
    ActiveMasterGuard::class,
    AdminCommissionService::class,
    AdminRegisterRequestValidator::class,
    RoleResolutionService::class,
    SalesCalendar::class,
    AuditLogService::class,
    AuditLogWriter::class,
)
class DuplicateTestConfig {

    @Bean
    fun transactionManager(dataSource: DataSource): PlatformTransactionManager =
        SpringTransactionManager(dataSource, DatabaseConfig { defaultMaxAttempts = 1 })

    @Bean
    @Primary
    fun exposedTransactionAttributeSource() = ExposedSpringTransactionAttributeSource()
}

/** 계정 생성을 요청할 활성 최고 관리자를 저장하고 ID를 돌려준다. 열려 있는 트랜잭션 안에서 부른다 */
fun saveActiveMaster(): UUID {
    val loginId = "mst" + UUID.randomUUID().toString().replace("-", "").take(12)
    val member = MemberEntity.createAdmin(loginId, "encoded", "$loginId@example.com", "01012345678", "최고관리자")
    MemberRoleEntity.create(member, RoleEntity.find { RoleTable.name eq MemberType.ADMIN_MASTER.name }.single())

    return member.id.value
}

/** 등록 Facade를 띄운다. 비밀번호 계산은 고정 해시를 돌려주고, 세션과 지역 포트는 등록 흐름에서 부르지 않으므로 스텁 없는 목이다 */
fun duplicateTestContext(dataSource: DataSource): AnnotationConfigApplicationContext = AnnotationConfigApplicationContext().apply {
    registerBean(DataSource::class.java, Supplier<DataSource> { dataSource })
    registerBean(
        PasswordVerifier::class.java,
        Supplier<PasswordVerifier> { mockk<PasswordVerifier> { every { encode(any()) } returns "encoded-password" } },
    )
    registerBean(LoginSessionService::class.java, Supplier<LoginSessionService> { mockk<LoginSessionService>() })
    registerBean(RegionLookupPort::class.java, Supplier<RegionLookupPort> { mockk<RegionLookupPort>() })
    register(DuplicateTestConfig::class.java)
    refresh()
}
