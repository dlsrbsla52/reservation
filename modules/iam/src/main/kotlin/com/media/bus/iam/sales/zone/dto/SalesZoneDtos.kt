package com.media.bus.iam.sales.zone.dto

import com.media.bus.iam.sales.zone.entity.enums.ZoneType
import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Size
import java.time.LocalDate
import java.util.*

/** 판매 구역 만들기 요청 */
data class CreateSalesZoneRequest(
    @field:NotBlank(message = "구역 이름을 입력해주세요.")
    @field:Size(max = 50, message = "구역 이름은 50자 이하로 입력해주세요.")
    val name: String,
    @param:Schema(description = "구역 종류 (PARTNER | STAFF | COMMON)")
    @field:NotNull(message = "구역 종류를 선택해주세요.")
    val zoneType: ZoneType,
    @param:Schema(description = "파트너 회사 ID. PARTNER면 필수, 아니면 비운다")
    val agencyId: UUID?,
)

/** 판매 구역 이름 바꾸기 요청 */
data class RenameSalesZoneRequest(
    @field:NotBlank(message = "구역 이름을 입력해주세요.")
    @field:Size(max = 50, message = "구역 이름은 50자 이하로 입력해주세요.")
    val name: String,
)

/** 구역에 지역 넣기 요청 */
data class AddSalesZoneDistrictsRequest(
    @param:Schema(description = "시도 2자리 또는 시군구 5자리 코드 1~50개")
    @field:Size(min = 1, max = 50, message = "지역은 1개 이상 50개 이하로 선택해주세요.")
    val regionCodes: List<String>,
    @param:Schema(description = "적용 시작일(yyyy-MM-dd, 포함)")
    @field:NotNull(message = "적용 시작일을 입력해주세요.")
    val effectiveFrom: LocalDate,
)

/** 구역에 넣은 지역 */
data class SalesZoneDistrict(
    val id: UUID,
    val regionCode: String,
    val regionName: String,
    val effectiveFrom: LocalDate,
    val effectiveTo: LocalDate?,
)

/** 지역 빼기 결과. regionCode와 previous 값은 처리한 배정의 지역과 바꾸기 전 기간이고, removed는 마지막 적용일이 시작일보다 앞이라 배정을 지웠는지다 */
data class SalesZoneDistrictEnd(
    val before: SalesZone,
    val after: SalesZone,
    val regionCode: String,
    val previousEffectiveFrom: LocalDate,
    val previousEffectiveTo: LocalDate?,
    val removed: Boolean,
)

/** 판매 구역 */
data class SalesZone(
    val id: UUID,
    val name: String,
    val zoneType: ZoneType,
    val agencyId: UUID?,
    val agencyName: String?,
    val districts: List<SalesZoneDistrict>,
)
