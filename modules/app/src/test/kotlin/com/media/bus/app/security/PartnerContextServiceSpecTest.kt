package com.media.bus.app.security

import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiFixture.Companion.MEMBER_NAME
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.common.exceptions.BaseException
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.iam.auth.result.AuthResult
import com.media.bus.iam.partner.service.PartnerContext
import com.media.bus.iam.partner.service.PartnerContextService
import com.media.bus.iam.sales.entity.SalesAgencyEntity
import com.media.bus.iam.sales.entity.enums.SalesAgencyStatus
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import java.util.*

/** 파트너 API가 부를 때마다 쓰는 회사 확인을 실제 DB로 확인한다 */
@BusAppContextTest
@Import(PartnerApiTestConfig::class)
@DisplayName("파트너 회사 확인")
class PartnerContextServiceSpecTest {

    @Autowired
    private lateinit var api: PartnerApiFixture

    @Autowired
    private lateinit var partnerContextService: PartnerContextService

    @BeforeEach
    fun setUp() = api.prepareTables()

    @Test
    fun `거래 중인 회사에 속한 파트너면 계정과 회사를 돌려준다`() {
        val agencyId = api.saveAgency()
        val partner = api.createPartner(agencyId)
        val agencyName = api.inTransaction { SalesAgencyEntity[agencyId].name }

        assertThat(partnerContextService.require(partner.id))
            .isEqualTo(PartnerContext(partner.id, partner.loginId, MEMBER_NAME, agencyId, agencyName))
    }

    @Test
    fun `거래가 중지되면 거절하고 다시 거래하면 돌려준다`() {
        val agencyId = api.saveAgency()
        val partner = api.createPartner(agencyId)

        api.changeAgency(agencyId, SalesAgencyStatus.INACTIVE)
        assertNotAllowed(partner.id)

        api.changeAgency(agencyId, SalesAgencyStatus.ACTIVE)
        assertThat(partnerContextService.require(partner.id).agencyId).isEqualTo(agencyId)
    }

    @Test
    fun `회사에 연결되지 않은 파트너와 관리자와 일반 회원과 없는 회원은 거절한다`() {
        assertNotAllowed(api.saveMember(MemberType.PARTNER).id)
        assertNotAllowed(api.saveMember(MemberType.ADMIN_MASTER).id)
        assertNotAllowed(api.saveMember(MemberType.MEMBER).id)
        assertNotAllowed(UUID.randomUUID())
    }

    @Test
    fun `회원들의 이름을 한 번에 돌려주고 없는 회원은 뺀다`() {
        val partner = api.createPartner()
        val admin = api.saveMember(MemberType.ADMIN_USER)

        assertThat(partnerContextService.findNames(listOf(partner.id, admin.id, partner.id, UUID.randomUUID())))
            .isEqualTo(mapOf(partner.id to MEMBER_NAME, admin.id to MEMBER_NAME))
        assertThat(partnerContextService.findNames(emptyList())).isEmpty()
    }

    private fun assertNotAllowed(memberId: UUID) {
        assertThatThrownBy { partnerContextService.require(memberId) }
            .isInstanceOf(BaseException::class.java)
            .extracting("result")
            .isEqualTo(AuthResult.PARTNER_NOT_ALLOWED)
    }
}
