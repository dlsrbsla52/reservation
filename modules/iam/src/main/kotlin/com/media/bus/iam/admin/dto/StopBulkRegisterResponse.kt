package com.media.bus.iam.admin.dto

import com.media.bus.iam.port.dto.stop.StopBulkRegisterInfo
import io.swagger.v3.oas.annotations.media.Schema

@Schema(description = "정류소 일괄 등록 결과")
data class StopBulkRegisterResponse(
    @param:Schema(description = "신규 저장된 정류소 수")
    val savedCount: Int,
    @param:Schema(description = "변경 감지로 업데이트된 정류소 수")
    val updatedCount: Int,
    @param:Schema(description = "변경 없이 건너뜀 정류소 수")
    val skippedCount: Int,
    @param:Schema(description = "표준 정류소 ID 형식·좌표 불량으로 등록이 거부된 정류소 수. 모든 행이 거부되면 이 응답 대신 500 오류다")
    val failedCount: Int,
    @param:Schema(description = "공공 API 전체 정류소 수")
    val totalCount: Int,
) {

    companion object {

        fun of(info: StopBulkRegisterInfo) = StopBulkRegisterResponse(
            savedCount = info.savedCount,
            updatedCount = info.updatedCount,
            skippedCount = info.skippedCount,
            failedCount = info.failedCount,
            totalCount = info.totalCount,
        )
    }
}
