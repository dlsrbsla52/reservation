package com.media.bus.iam.port

import com.media.bus.iam.port.dto.reservation.CreatePricingPolicyRequest
import com.media.bus.iam.port.dto.reservation.PricingPolicyInfo
import java.util.*

/** 계약 판매 조건 관리가 쓰는 reservation 모듈 포트 */
interface ContractPricingAdminPort {

    /** 계약 판매 조건 판을 적용 시작일이 늦은 순으로 조회한다. */
    fun getPricingPolicies(): List<PricingPolicyInfo>

    /** 내일 이후에 적용할 판매 조건 판을 등록한다. */
    fun createPricingPolicy(request: CreatePricingPolicyRequest, adminId: UUID): PricingPolicyInfo

    /** 아직 적용이 시작되지 않은 판매 조건 판을 지우고, 지운 판을 돌려준다. */
    fun deletePricingPolicy(policyId: UUID): PricingPolicyInfo
}
