package com.media.bus.iam.sales.dto

import com.media.bus.iam.sales.entity.SalesAgencyEntity
import com.media.bus.iam.sales.entity.enums.SalesAgencyStatus
import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Size
import java.time.OffsetDateTime
import java.util.*

/** 대행사 등록 요청. 새 대행사는 거래 중(ACTIVE)으로 시작한다 */
data class CreateSalesAgencyRequest(
    @param:Schema(description = "대행사 이름(앞뒤 공백 제거, 100자 이하, 중복 불가)")
    @field:NotBlank(message = "대행사 이름을 입력해주세요.")
    @field:Size(max = 100, message = "대행사 이름은 100자 이하로 입력해주세요.")
    val name: String,
)

/** 대행사 수정 요청. 이름과 거래 상태를 모두 보낸다 */
data class UpdateSalesAgencyRequest(
    @param:Schema(description = "대행사 이름(앞뒤 공백 제거, 100자 이하, 중복 불가)")
    @field:NotBlank(message = "대행사 이름을 입력해주세요.")
    @field:Size(max = 100, message = "대행사 이름은 100자 이하로 입력해주세요.")
    val name: String,
    @param:Schema(description = "거래 상태 (ACTIVE | INACTIVE)")
    @field:NotNull(message = "거래 상태를 선택해주세요.")
    val status: SalesAgencyStatus,
)

/** 대행사 응답 */
data class SalesAgencyResponse(
    val id: UUID,
    val name: String,
    val status: SalesAgencyStatus,
    val createdBy: UUID,
    val updatedBy: UUID,
    val createdAt: OffsetDateTime,
    val updatedAt: OffsetDateTime,
) {
    companion object {
        fun from(entity: SalesAgencyEntity) = SalesAgencyResponse(
            id = entity.id.value,
            name = entity.name,
            status = entity.status,
            createdBy = entity.createdBy,
            updatedBy = entity.updatedBy,
            createdAt = entity.createdAt,
            updatedAt = entity.updatedAt,
        )
    }
}

/** 대행사 수정 전후 값. 감사 기록에 쓴다 */
data class SalesAgencyChange(
    val before: SalesAgencyResponse,
    val after: SalesAgencyResponse,
)
