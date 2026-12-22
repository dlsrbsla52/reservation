package com.media.bus.iam.admin.dto

import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import java.time.OffsetDateTime
import java.util.*

/** 계약 대상(병원 등). 같은 이름과 같은 사업자등록번호가 여럿일 수 있다 */
data class ContractTarget(
    val id: UUID,
    val name: String,
    @param:Schema(description = "하이픈 없는 숫자 10자리")
    val businessNo: String?,
    val address: String?,
    val memo: String?,
    @param:Schema(description = "ACTIVE | INACTIVE")
    val status: String,
    val createdAt: OffsetDateTime,
)

/** 계약 대상 등록 요청. 사업자등록번호는 비우거나 숫자 10자리이고 하이픈은 빼고 저장한다 */
data class CreateContractTargetRequest(
    @field:NotBlank(message = "이름을 입력해주세요.")
    @field:Size(max = 100, message = "이름은 100자 이하로 입력해주세요.")
    val name: String,
    val businessNo: String?,
    @field:Size(max = 200, message = "주소는 200자 이하로 입력해주세요.")
    val address: String?,
    @field:Size(max = 500, message = "메모는 500자 이하로 입력해주세요.")
    val memo: String?,
)

/** 계약 대상 수정 요청. 모든 칸을 새 값으로 바꾼다 */
data class UpdateContractTargetRequest(
    @field:NotBlank(message = "이름을 입력해주세요.")
    @field:Size(max = 100, message = "이름은 100자 이하로 입력해주세요.")
    val name: String,
    val businessNo: String?,
    @field:Size(max = 200, message = "주소는 200자 이하로 입력해주세요.")
    val address: String?,
    @field:Size(max = 500, message = "메모는 500자 이하로 입력해주세요.")
    val memo: String?,
    @field:NotBlank(message = "상태를 입력해주세요.")
    @param:Schema(description = "ACTIVE | INACTIVE")
    val status: String,
)
