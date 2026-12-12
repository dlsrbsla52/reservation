package com.media.bus.settlement.result

import com.media.bus.common.result.Result
import org.springframework.http.HttpStatus

/** 정산 결과 코드(`P` 접두사) */
enum class SettlementResult(
    override val code: String,
    override val message: String,
    private val httpStatus: HttpStatus = HttpStatus.BAD_REQUEST,
) : Result {

    INVALID_COMMISSION_RATE("P0001", "수수료율은 0 이상 100 이하여야 합니다.", HttpStatus.INTERNAL_SERVER_ERROR),
    INVALID_LOW_TIER_COUNT("P0002", "하위 구간 개수는 0 이상이어야 합니다.", HttpStatus.INTERNAL_SERVER_ERROR),
    INVALID_SALE_AMOUNT("P0003", "판매 금액은 0 이상이어야 합니다.", HttpStatus.INTERNAL_SERVER_ERROR),
    DUPLICATE_SALE_CONTRACT("P0004", "한 계약이 판매 목록에 두 번 들어 있습니다.", HttpStatus.INTERNAL_SERVER_ERROR),
    ;

    override fun httpStatus(): HttpStatus = httpStatus
}
