package com.media.bus.iam.sales.zone.result

import com.media.bus.common.result.Result
import com.media.bus.iam.auth.result.AuthResult
import org.springframework.http.HttpStatus

/** A0058에 겹친 지역과 구역을 덧붙인 결과. 코드와 상태는 AuthResult와 같다 */
data class SalesZoneOverlapResult(
    private val detail: String,
) : Result {

    override val code: String
        get() = BASE.code

    override val message: String
        get() = "${BASE.message} $detail"

    override fun httpStatus(): HttpStatus = BASE.httpStatus()

    private companion object {

        val BASE = AuthResult.SALES_ZONE_DISTRICT_OVERLAP
    }
}
