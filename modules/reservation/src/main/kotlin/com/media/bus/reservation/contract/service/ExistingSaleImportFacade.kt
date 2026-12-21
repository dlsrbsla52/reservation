package com.media.bus.reservation.contract.service

import com.media.bus.reservation.contract.dto.request.ExistingSaleRow
import com.media.bus.reservation.contract.dto.response.ExistingSaleRowResult

/** 기존 판매분을 계약으로 넣는 Facade. 줄마다 트랜잭션 하나다 */
class ExistingSaleImportFacade {

    /** 저장하지 않고 결과만 돌려준다. 결과는 요청 순서다 */
    fun preview(rows: List<ExistingSaleRow>): List<ExistingSaleRowResult> = TODO()

    /** 넣을 수 있는 줄만 넣는다. 결과는 요청 순서다 */
    fun importAll(rows: List<ExistingSaleRow>): List<ExistingSaleRowResult> = TODO()
}
