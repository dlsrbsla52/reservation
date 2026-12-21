package com.media.bus.iam.admin.facade

import com.media.bus.iam.admin.dto.ExistingSaleResponse
import com.media.bus.iam.admin.dto.ExistingSaleRow
import java.util.*

/** 판매 목록에서 정류장을 찾아 계약으로 넣는 Facade. 감사 로그에는 건수만 남긴다 */
class AdminExistingSaleFacade {

    fun preview(rows: List<ExistingSaleRow>): ExistingSaleResponse = TODO()

    fun importAll(adminId: UUID, rows: List<ExistingSaleRow>): ExistingSaleResponse = TODO()
}
