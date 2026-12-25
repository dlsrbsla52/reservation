package com.media.bus.iam.admin.controller

import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.iam.admin.facade.AdminBusinessContractFacade
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.OffsetDateTime
import java.util.*

/** 검색어 길이·기간·페이지 보정은 reservation의 `InternalContractFacadeTest`가, 관리자 API의 응답은 app의 `AdminInputRuleSpecTest`가 확인한다 */
@DisplayName("AdminContractController")
class AdminContractControllerTest {

    private val facade = mockk<AdminBusinessContractFacade>()
    private val controller = AdminContractController(facade)

    @Test
    fun `전체 계약 검색은 조건과 페이지 값을 고치지 않고 넘긴다`() {
        val from = OffsetDateTime.parse("2026-07-02T00:00:00+09:00")
        val to = OffsetDateTime.parse("2026-07-01T00:00:00+09:00")
        val keyword = "a".repeat(101)
        every { facade.searchContracts(null, null, null, keyword, from, to, -1, 101) } returns PageResult(emptyList(), 0L, 100, 0)

        controller.searchContracts(
            memberId = null,
            stopId = null,
            status = null,
            keyword = keyword,
            contractStartFrom = from,
            contractStartTo = to,
            page = -1,
            size = 101,
        )

        verify(exactly = 1) { facade.searchContracts(null, null, null, keyword, from, to, -1, 101) }
    }

    @Test
    fun `회원 계약 조회도 페이지 값을 고치지 않고 넘긴다`() {
        val memberId = UUID.randomUUID()
        val admin = MemberPrincipal(UUID.randomUUID(), MemberType.ADMIN_MASTER, true, emptySet(), LoginSite.ADMIN)
        every { facade.getContractByMemberId(admin.id, memberId, -1, 101) } returns mockk()

        controller.getMemberContracts(admin, memberId, -1, 101)

        verify(exactly = 1) { facade.getContractByMemberId(admin.id, memberId, -1, 101) }
    }
}
