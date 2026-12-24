package com.media.bus.iam.partner.facade

import com.media.bus.iam.auth.result.AuthResult
import com.media.bus.iam.partner.service.BookingAgency
import com.media.bus.iam.port.dto.stop.ManagedStopInfo
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/** 승인 규칙의 결과와 순서를 확인한다 */
@DisplayName("부킹 승인 규칙")
class BookingApprovalRulesTest {

    private val trading = BookingAgency("테스트 회사", true)
    private val stopped = BookingAgency("테스트 회사", false)
    private val graded = ManagedStopInfo("S", true)
    private val ungraded = ManagedStopInfo(null, true)

    @Test
    fun `거래 중인 회사와 등급이 있는 정류장이면 걸리지 않는다`() {
        assertThat(BookingApprovalRules.firstFailure(trading, graded)).isNull()
    }

    @Test
    fun `부킹 가능 여부가 거짓이어도 등급이 있으면 걸리지 않는다`() {
        assertThat(BookingApprovalRules.firstFailure(trading, ManagedStopInfo("S", false))).isNull()
    }

    @Test
    fun `거래 중지된 회사나 찾지 못한 회사는 A0063이다`() {
        assertThat(listOf(stopped, null).map { BookingApprovalRules.firstFailure(it, graded) })
            .containsOnly(AuthResult.BOOKING_AGENCY_INACTIVE)
        assertThat(AuthResult.BOOKING_AGENCY_INACTIVE.code).isEqualTo("A0063")
    }

    @Test
    fun `등급이 없는 정류장이나 찾지 못한 정류장은 R0015이다`() {
        assertThat(listOf(ungraded, null).map { BookingApprovalRules.firstFailure(trading, it) })
            .containsOnly(BookingRuleResult.STOP_NOT_GRADED)
        assertThat(BookingRuleResult.STOP_NOT_GRADED.code).isEqualTo("R0015")
    }

    @Test
    fun `둘 다 걸리면 거래 중지가 먼저다`() {
        assertThat(BookingApprovalRules.firstFailure(stopped, ungraded)).isEqualTo(AuthResult.BOOKING_AGENCY_INACTIVE)
        assertThat(BookingApprovalRules.firstFailure(null, null)).isEqualTo(AuthResult.BOOKING_AGENCY_INACTIVE)
    }
}
