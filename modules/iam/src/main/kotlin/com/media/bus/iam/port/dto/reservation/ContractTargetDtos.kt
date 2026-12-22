package com.media.bus.iam.port.dto.reservation

import java.time.OffsetDateTime
import java.util.*

/** 계약 대상 (`ContractTargetAdminPort` 응답). status는 ACTIVE | INACTIVE, businessNo는 하이픈 없는 숫자 10자리다 */
data class ContractTargetInfo(
    val id: UUID,
    val name: String,
    val businessNo: String?,
    val address: String?,
    val memo: String?,
    val status: String,
    val createdAt: OffsetDateTime,
)

/** 계약 대상 등록 (`ContractTargetAdminPort` 입력). businessNo는 받은 그대로 넘기고 reservation이 정리한다 */
data class ContractTargetCreateCommand(
    val name: String,
    val businessNo: String?,
    val address: String?,
    val memo: String?,
)

/** 계약 대상 수정 (`ContractTargetAdminPort` 입력). status는 계약 대상 상태 이름이다 */
data class ContractTargetUpdateCommand(
    val name: String,
    val businessNo: String?,
    val address: String?,
    val memo: String?,
    val status: String,
)

/** 계약 대상 수정 결과. changedFields는 값이 바뀐 칸 이름이고 감사 로그에는 이것만 남긴다 */
data class ContractTargetChangeInfo(
    val target: ContractTargetInfo,
    val changedFields: List<String>,
)
