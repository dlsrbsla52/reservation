package com.media.bus.settlement.rate

import com.media.bus.common.exceptions.ServiceException
import com.media.bus.common.time.SEOUL_ZONE
import com.media.bus.settlement.result.SettlementResult
import org.slf4j.LoggerFactory
import java.math.BigDecimal
import java.time.OffsetDateTime
import java.time.YearMonth
import java.util.*

/** 시도·시군구 코드로 구분하는 자치구 */
data class DistrictCode(
    val sidoCode: String,
    val sigunguCode: String,
)

/** 할증 여부를 판정하기 전의 판매 한 건(정류장별 계약) */
data class SaleRecord(
    val contractId: UUID,
    val sellerId: UUID,
    val signedAt: OffsetDateTime,
    val monthlyAmount: BigDecimal,
    val district: DistrictCode,
    val free: Boolean,
)

/** 순위를 따로 매기는 단위인 판매자와 체결 월(서울 시각) */
data class SalesKey(
    val sellerId: UUID,
    val month: YearMonth,
)

/** 판매 원본을 판매자·체결 월로 묶고 할증 자치구를 판정해 요율 계산 입력을 만든다 */
object MonthlySales {

    private val log = LoggerFactory.getLogger(javaClass)

    /** 음수 금액이나 중복 계약이 있으면 계약 ID를 로그에 남기고 전체를 거절한다 */
    fun group(records: List<SaleRecord>, premiumDistricts: Set<DistrictCode>): Map<SalesKey, List<SaleItem>> {
        rejectNegativeAmounts(records)
        rejectDuplicateContracts(records)

        return records.groupBy(
            keySelector = { SalesKey(it.sellerId, YearMonth.from(it.signedAt.atZoneSameInstant(SEOUL_ZONE))) },
            valueTransform = { it.toSaleItem(premiumDistricts) },
        )
    }

    private fun rejectNegativeAmounts(records: List<SaleRecord>) {
        val contractIds = records.filter { it.monthlyAmount.signum() < 0 }.map { it.contractId }

        if (contractIds.isNotEmpty()) {
            log.error("[MonthlySales] 판매 금액이 음수인 계약이 있음. contractIds={}", contractIds)

            throw ServiceException(SettlementResult.INVALID_SALE_AMOUNT)
        }
    }

    private fun rejectDuplicateContracts(records: List<SaleRecord>) {
        val contractIds = records.groupingBy { it.contractId }.eachCount().filterValues { it > 1 }.keys

        if (contractIds.isNotEmpty()) {
            log.error("[MonthlySales] 판매 목록에 두 번 이상 든 계약이 있음. contractIds={}", contractIds)

            throw ServiceException(SettlementResult.DUPLICATE_SALE_CONTRACT)
        }
    }

    private fun SaleRecord.toSaleItem(premiumDistricts: Set<DistrictCode>) = SaleItem(
        contractId = contractId,
        signedAt = signedAt,
        monthlyAmount = monthlyAmount,
        premiumDistrict = district in premiumDistricts,
        free = free,
    )
}
