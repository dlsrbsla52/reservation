package com.media.bus.iam.partner.facade

import com.media.bus.common.result.Result
import com.media.bus.iam.auth.result.AuthResult
import com.media.bus.iam.partner.service.BookingAgency
import com.media.bus.iam.port.dto.stop.ManagedStopInfo
import org.springframework.http.HttpStatus

/** iam이 부킹 건별 결과로 내는 reservation 코드. 코드와 문구는 ReservationResult와 같다(모듈 의존이 없어 따로 둔다) */
enum class BookingRuleResult(
    override val code: String,
    override val message: String,
    private val status: HttpStatus,
) : Result {
    STOP_NOT_GRADED("R0015", "부킹할 수 없는 정류장입니다.", HttpStatus.CONFLICT),
    ;

    override fun httpStatus(): HttpStatus = status
}

/** 승인 규칙이 보는 값. 미리 묶음으로 읽어 넘기고, 회사나 정류장을 찾지 못했으면 null이다 */
data class ApprovalFacts(
    val agency: BookingAgency?,
    val stop: ManagedStopInfo?,
)

/** 승인 규칙 목록. 거래 중지(A0063) → 등급(R0015) 순서로 처음 걸린 결과를 쓴다. 상태와 계약은 reservation이 본다 */
object BookingApprovalRules {

    private val rules: List<(ApprovalFacts) -> Result?> = listOf(
        { facts -> tradingAgency(facts.agency) },
        { facts -> gradedStop(facts.stop) },
    )

    /** 처음 걸린 규칙의 결과. 모두 지나면 null이다 */
    fun firstFailure(facts: ApprovalFacts): Result? = rules.firstNotNullOfOrNull { it(facts) }

    /** 회사가 거래 중이 아니면 A0063이다. 확정도 이 규칙을 쓴다 */
    fun tradingAgency(agency: BookingAgency?): Result? = AuthResult.BOOKING_AGENCY_INACTIVE.takeIf { agency?.trading != true }

    /** 정류장에 지금 등급이 없으면 R0015이다 */
    fun gradedStop(stop: ManagedStopInfo?): Result? = BookingRuleResult.STOP_NOT_GRADED.takeIf { stop?.grade == null }
}
