package com.media.bus.iam.admin.dto

import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import java.time.OffsetDateTime
import java.util.*

private const val RAW_TEXT_MAX = 2000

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

/** 계약 대상 등록 요청. 글자 수는 reservation이 공백을 정리한 뒤에 보고 여기서는 요청 크기만 막는다 */
data class CreateContractTargetRequest(
    @field:NotBlank(message = "이름을 입력해주세요.")
    @field:Size(max = RAW_TEXT_MAX, message = "이름이 너무 깁니다.")
    @param:Schema(description = "줄바꿈과 앞뒤 공백을 뺀 뒤 1~100자")
    val name: String,
    @param:Schema(description = "비우거나 숫자 10자리. 하이픈은 빼고 저장한다")
    val businessNo: String?,
    @field:Size(max = RAW_TEXT_MAX, message = "주소가 너무 깁니다.")
    @param:Schema(description = "줄바꿈과 앞뒤 공백을 뺀 뒤 200자까지. 비면 비운 것으로 저장한다")
    val address: String?,
    @field:Size(max = RAW_TEXT_MAX, message = "메모가 너무 깁니다.")
    @param:Schema(description = "앞뒤 공백을 뺀 뒤 500자까지. 비면 비운 것으로 저장한다")
    val memo: String?,
)

/** 계약 대상 수정 요청. 모든 칸을 새 값으로 바꾸고, 글자 수는 reservation이 공백을 정리한 뒤에 본다 */
data class UpdateContractTargetRequest(
    @field:NotBlank(message = "이름을 입력해주세요.")
    @field:Size(max = RAW_TEXT_MAX, message = "이름이 너무 깁니다.")
    @param:Schema(description = "줄바꿈과 앞뒤 공백을 뺀 뒤 1~100자")
    val name: String,
    @param:Schema(description = "비우거나 숫자 10자리. 하이픈은 빼고 저장한다")
    val businessNo: String?,
    @field:Size(max = RAW_TEXT_MAX, message = "주소가 너무 깁니다.")
    @param:Schema(description = "줄바꿈과 앞뒤 공백을 뺀 뒤 200자까지. 비면 비운 것으로 저장한다")
    val address: String?,
    @field:Size(max = RAW_TEXT_MAX, message = "메모가 너무 깁니다.")
    @param:Schema(description = "앞뒤 공백을 뺀 뒤 500자까지. 비면 비운 것으로 저장한다")
    val memo: String?,
    @field:NotBlank(message = "상태를 입력해주세요.")
    @param:Schema(description = "ACTIVE | INACTIVE")
    val status: String,
)
