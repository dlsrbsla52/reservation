package com.media.bus.reservation.contracttarget.dto

import com.media.bus.reservation.contracttarget.entity.enums.ContractTargetStatus
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import java.time.OffsetDateTime
import java.util.*

/** 계약 대상 등록. 글자 수는 Facade가 공백을 정리한 뒤에 본다. 사업자등록번호는 하이픈을 빼고 숫자 10자리로 저장하고, 비어 있으면 null로 본다 */
data class CreateContractTargetCommand(
    @field:NotBlank
    @field:Size(max = 100)
    val name: String,
    val businessNo: String?,
    @field:Size(max = 200)
    val address: String?,
    @field:Size(max = 500)
    val memo: String?,
)

/** 계약 대상 수정. 모든 칸을 새 값으로 바꾼다 */
data class UpdateContractTargetCommand(
    @field:NotBlank
    @field:Size(max = 100)
    val name: String,
    val businessNo: String?,
    @field:Size(max = 200)
    val address: String?,
    @field:Size(max = 500)
    val memo: String?,
    val status: ContractTargetStatus,
)

/** 계약 대상 검색 조건. keyword는 이름·주소(공백과 영문 대소문자 무시)·사업자등록번호(하이픈 무시)의 일부다 */
data class ContractTargetSearchCondition(
    val keyword: String?,
    val status: ContractTargetStatus?,
)

/** 계약 대상 */
data class ContractTargetView(
    val id: UUID,
    val name: String,
    val businessNo: String?,
    val address: String?,
    val memo: String?,
    val status: ContractTargetStatus,
    val createdAt: OffsetDateTime,
)

/** 계약 대상 수정 결과. changedFields는 값이 바뀐 칸 이름(name, businessNo, address, memo, status)이다 */
data class ContractTargetChange(
    val target: ContractTargetView,
    val changedFields: List<String>,
)
